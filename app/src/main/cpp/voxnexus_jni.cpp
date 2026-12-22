// Thin JNI shim over libvoxnexus-mt (voxnexus-mt.cpp v0.1.3, MIT).
// Kotlin side: com.literate.novel.data.translate.VoxNexusEngine.
//
// The C API speaks standard UTF-8; JNI's GetStringUTFChars/NewStringUTF
// speak modified UTF-8 (supplementary characters become surrogate-pair
// encodings). Convert explicitly in both directions so emoji and other
// supplementary characters survive the boundary.
#include <jni.h>

#include <cstdint>
#include <mutex>
#include <new>
#include <string>
#include <vector>

#include "voxnexus-mt.h"

namespace {

// RAII release for GetStringChars buffers, also on allocation failure.
struct StringCharsGuard {
    JNIEnv* env;
    jstring value;
    const jchar* chars;
    ~StringCharsGuard() {
        if (chars != nullptr) env->ReleaseStringChars(value, chars);
    }
};

// Java string -> standard UTF-8. Returns false when a Java exception is
// pending (e.g. OutOfMemoryError from GetStringChars); the caller must
// return immediately without further JNI calls. Unpaired surrogates map
// to U+FFFD. May throw std::bad_alloc.
bool toUtf8(JNIEnv* env, jstring value, std::string& out) {
    out.clear();
    if (value == nullptr) return true;
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return false;
    StringCharsGuard guard{env, value, chars};
    out.reserve(static_cast<size_t>(length));
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF) {
            if (i + 1 < length && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
                ++i;
            } else {
                cp = 0xFFFD;
            }
        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    return true;
}

// Standard UTF-8 -> Java string. Invalid sequences map to U+FFFD.
// May throw std::bad_alloc; returns nullptr with a pending Java
// exception when NewString itself fails.
jstring fromUtf8(JNIEnv* env, const char* utf8) {
    if (utf8 == nullptr) return nullptr;
    std::vector<jchar> units;
    const auto* p = reinterpret_cast<const unsigned char*>(utf8);
    while (*p != '\0') {
        uint32_t cp;
        size_t extra;
        if (*p < 0x80) {
            cp = *p;
            extra = 0;
        } else if ((*p & 0xE0) == 0xC0) {
            cp = *p & 0x1F;
            extra = 1;
        } else if ((*p & 0xF0) == 0xE0) {
            cp = *p & 0x0F;
            extra = 2;
        } else if ((*p & 0xF8) == 0xF0) {
            cp = *p & 0x07;
            extra = 3;
        } else {
            cp = 0xFFFD;
            extra = 0;
        }
        bool valid = cp != 0xFFFD || extra == 0;
        for (size_t k = 1; valid && k <= extra; ++k) {
            if ((p[k] & 0xC0) != 0x80) {
                valid = false;
            } else {
                cp = (cp << 6) | (p[k] & 0x3F);
            }
        }
        // Reject overlong forms, surrogates, and values past U+10FFFF.
        const uint32_t minCp = extra == 1 ? 0x80 : extra == 2 ? 0x800 : extra == 3 ? 0x10000 : 0;
        if (!valid || cp < minCp || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            units.push_back(0xFFFD);
            ++p;
            continue;
        }
        p += extra + 1;
        if (cp < 0x10000) {
            units.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            units.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            units.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(units.data(), static_cast<jsize>(units.size()));
}

jstring errorString(JNIEnv* env, voxnexus_mt_status status) {
    std::string message = voxnexus_mt_status_str(status);
    const char* detail = voxnexus_mt_last_error();
    if (detail != nullptr && detail[0] != '\0') {
        message += ": ";
        message += detail;
    }
    return fromUtf8(env, message.c_str());
}

// ggml backend registration, declared directly to avoid vendoring the
// ggml headers for two functions. libggml.so is linked in CMakeLists.
extern "C" {
void* ggml_backend_load(const char* path);
size_t ggml_backend_reg_count(void);
}

// With extractNativeLibs=false there is no extracted native-lib
// directory for ggml to scan for libggml-cpu*.so, and the engine's
// filesystem discovery (next to libvoxnexus-mt, bin/../lib, exe dir,
// cwd) finds nothing inside the APK. Register the packaged backend
// modules by soname instead: the Android linker resolves sonames from
// the APK, and ggml scores each variant against the CPU features, the
// same selection its directory scan performs. Failures are ignored;
// voxnexus_mt_init still reports a clear error if no backend registers.
//
// The registry is process-global and the count guard is check-then-act,
// so hold a mutex across check and loads: without it two concurrent
// first opens both see count 0 and register the same backends twice,
// and an open that starts mid-registration sees count > 0 after the
// first variant lands and inits against a partial registry while the
// other thread is still mutating it. A mutex (not call_once) keeps the
// retry path when every load fails and the count stays 0.
std::mutex backendRegistrationMutex;

void registerCpuBackends() {
    std::lock_guard<std::mutex> lock(backendRegistrationMutex);
    if (ggml_backend_reg_count() > 0) return;
    static const char* const kBackends[] = {
        "libggml-cpu.so",  // armeabi-v7a single backend
        "libggml-cpu-android_armv8.0_1.so",
        "libggml-cpu-android_armv8.2_1.so",
        "libggml-cpu-android_armv8.2_2.so",
        "libggml-cpu-android_armv8.6_1.so",
        "libggml-cpu-android_armv9.0_1.so",
        "libggml-cpu-android_armv9.2_1.so",
        "libggml-cpu-android_armv9.2_2.so",
    };
    for (const char* backend : kBackends) {
        ggml_backend_load(backend);
    }
}

void setError(JNIEnv* env, jobjectArray errorOut, jstring message) {
    if (errorOut != nullptr && message != nullptr) {
        env->SetObjectArrayElement(errorOut, 0, message);
    }
}

// Report a C++ allocation failure as a Java OutOfMemoryError, unless a
// Java exception is already pending (then preserve it untouched).
void throwOutOfMemory(JNIEnv* env) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/OutOfMemoryError");
    if (cls != nullptr) env->ThrowNew(cls, "VoxNexus JNI allocation failed");
}

}  // namespace

extern "C" {

// Returns the native context pointer as a long, or 0 on failure with
// errorOut[0] set to a human-readable message.
JNIEXPORT jlong JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeInit(
        JNIEnv* env, jobject /*thiz*/, jstring modelPath, jobjectArray errorOut) {
    try {
        std::string path;
        if (!toUtf8(env, modelPath, path)) return 0;
        registerCpuBackends();
        voxnexus_mt_context* ctx = nullptr;
        const voxnexus_mt_status status = voxnexus_mt_init(path.c_str(), nullptr, &ctx);
        if (status != VOXNEXUS_MT_OK || ctx == nullptr) {
            setError(env, errorOut, errorString(env, status));
            return 0;
        }
        return reinterpret_cast<jlong>(ctx);
    } catch (const std::bad_alloc&) {
        throwOutOfMemory(env);
        return 0;
    }
}

struct ProgressBridge {
    JNIEnv* env;
    jobject callback;
    jmethodID method;
    bool failed = false;
};

static bool progressCallback(const char* text, void* userData) {
    auto* bridge = static_cast<ProgressBridge*>(userData);
    if (bridge->failed) return false;
    jstring partial = fromUtf8(bridge->env, text);
    if (partial == nullptr) {
        bridge->failed = true;
        return false;
    }
    const jboolean keepGoing = bridge->env->CallBooleanMethod(
            bridge->callback, bridge->method, partial);
    bridge->env->DeleteLocalRef(partial);
    if (bridge->env->ExceptionCheck()) {
        bridge->failed = true;
        return false;
    }
    return keepGoing == JNI_TRUE;
}
// Synchronous translation of one paragraph, streaming partial text to
// the Kotlin callback on this thread when one is supplied. Returning
// false from the callback (or voxnexus_mt_cancel from another thread)
// stops generation. Returns null on failure with errorOut[0] set. A
// translation cut off at the output-token limit counts as failure:
// partial text must not reach the caller disguised as complete.
JNIEXPORT jstring JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeTranslate(
        JNIEnv* env, jobject /*thiz*/, jlong handle, jstring text,
        jstring sourceLang, jstring targetLang, jobject callback,
        jobjectArray errorOut) {
    voxnexus_mt_result result{};
    try {
        auto* ctx = reinterpret_cast<voxnexus_mt_context*>(handle);
        std::string input, source, target;
        if (!toUtf8(env, text, input) || !toUtf8(env, sourceLang, source) ||
            !toUtf8(env, targetLang, target)) {
            return nullptr;
        }
        voxnexus_mt_status status;
        if (callback == nullptr) {
            status = voxnexus_mt_translate(
                    ctx, input.c_str(), source.c_str(), target.c_str(), &result);
        } else {
            jclass cls = env->GetObjectClass(callback);
            jmethodID method = cls == nullptr ? nullptr : env->GetMethodID(
                    cls, "onProgress", "(Ljava/lang/String;)Z");
            if (method == nullptr) return nullptr;
            ProgressBridge bridge{env, callback, method, false};
            status = voxnexus_mt_translate_stream(
                    ctx, input.c_str(), source.c_str(), target.c_str(),
                    progressCallback, &bridge, &result);
            if (env->ExceptionCheck()) {
                voxnexus_mt_result_free(&result);
                return nullptr;
            }
        }
        if (status != VOXNEXUS_MT_OK || result.text == nullptr) {
            voxnexus_mt_result_free(&result);
            setError(env, errorOut, errorString(env, status));
            return nullptr;
        }
        if (result.truncated) {
            voxnexus_mt_result_free(&result);
            setError(env, errorOut,
                     fromUtf8(env, "VoxNexus translation truncated at output token limit"));
            return nullptr;
        }
        jstring output = fromUtf8(env, result.text);
        voxnexus_mt_result_free(&result);
        return output;
    } catch (const std::bad_alloc&) {
        voxnexus_mt_result_free(&result);
        throwOutOfMemory(env);
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeCancel(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    voxnexus_mt_cancel(reinterpret_cast<voxnexus_mt_context*>(handle));
}

JNIEXPORT void JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeFree(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    voxnexus_mt_free(reinterpret_cast<voxnexus_mt_context*>(handle));
}

JNIEXPORT jstring JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeVersionNative(
        JNIEnv* env, jobject /*thiz*/) {
    try {
        return fromUtf8(env, voxnexus_mt_version());
    } catch (const std::bad_alloc&) {
        throwOutOfMemory(env);
        return nullptr;
    }
}

}  // extern "C"

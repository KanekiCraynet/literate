// Thin JNI shim over libvoxnexus-mt (voxnexus-mt.cpp v0.1.3, MIT).
// Kotlin side: com.literate.novel.data.translate.VoxNexusEngine.
#include <jni.h>

#include <string>

#include "voxnexus-mt.h"

namespace {

std::string toStdString(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

jstring errorString(JNIEnv* env, voxnexus_mt_status status) {
    std::string message = voxnexus_mt_status_str(status);
    const char* detail = voxnexus_mt_last_error();
    if (detail != nullptr && detail[0] != '\0') {
        message += ": ";
        message += detail;
    }
    return env->NewStringUTF(message.c_str());
}

}  // namespace

extern "C" {

// Returns the native context pointer as a long, or 0 on failure with
// errorOut[0] set to a human-readable message.
JNIEXPORT jlong JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeInit(
        JNIEnv* env, jobject /*thiz*/, jstring modelPath, jobjectArray errorOut) {
    const std::string path = toStdString(env, modelPath);
    voxnexus_mt_context* ctx = nullptr;
    const voxnexus_mt_status status = voxnexus_mt_init(path.c_str(), nullptr, &ctx);
    if (status != VOXNEXUS_MT_OK || ctx == nullptr) {
        if (errorOut != nullptr) {
            env->SetObjectArrayElement(errorOut, 0, errorString(env, status));
        }
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
}

// Synchronous translation of one paragraph. Returns the translated text,
// or null on failure with errorOut[0] set.
JNIEXPORT jstring JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeTranslate(
        JNIEnv* env, jobject /*thiz*/, jlong handle, jstring text,
        jstring sourceLang, jstring targetLang, jobjectArray errorOut) {
    auto* ctx = reinterpret_cast<voxnexus_mt_context*>(handle);
    const std::string input = toStdString(env, text);
    const std::string source = toStdString(env, sourceLang);
    const std::string target = toStdString(env, targetLang);
    voxnexus_mt_result result{};
    const voxnexus_mt_status status =
            voxnexus_mt_translate(ctx, input.c_str(), source.c_str(), target.c_str(), &result);
    if (status != VOXNEXUS_MT_OK || result.text == nullptr) {
        voxnexus_mt_result_free(&result);
        if (errorOut != nullptr) {
            env->SetObjectArrayElement(errorOut, 0, errorString(env, status));
        }
        return nullptr;
    }
    jstring output = env->NewStringUTF(result.text);
    voxnexus_mt_result_free(&result);
    return output;
}

JNIEXPORT void JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeFree(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    voxnexus_mt_free(reinterpret_cast<voxnexus_mt_context*>(handle));
}

JNIEXPORT jstring JNICALL
Java_com_literate_novel_data_translate_VoxNexusEngine_nativeVersion(
        JNIEnv* env, jobject /*thiz*/) {
    return env->NewStringUTF(voxnexus_mt_version());
}

}  // extern "C"

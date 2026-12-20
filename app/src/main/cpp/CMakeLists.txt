cmake_minimum_required(VERSION 3.22)
project(literate_voxnexus_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Prebuilt voxnexus-mt.cpp v0.1.3 engine (MIT), shipped in jniLibs/<abi>/.
# The JNI shim only links libvoxnexus-mt; its DT_NEEDED entries pull in
# libllama/libggml/libc++_shared from the same native library directory,
# and ggml dlopen()s the libggml-cpu backend modules from there too
# Native libs load directly from the APK (useLegacyPackaging = false),
# so there is no extracted directory for ggml to scan; the shim
# pre-registers the backend modules by soname instead.
add_library(voxnexus-mt SHARED IMPORTED)
set_target_properties(voxnexus-mt PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/../jniLibs/${ANDROID_ABI}/libvoxnexus-mt.so")

# The shim also links libggml directly so it can pre-register the CPU
# backend by soname (see registerCpuBackends in voxnexus_jni.cpp).
add_library(ggml SHARED IMPORTED)
set_target_properties(ggml PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/../jniLibs/${ANDROID_ABI}/libggml.so")

add_library(literate_voxnexus_jni SHARED voxnexus_jni.cpp)
target_link_libraries(literate_voxnexus_jni PRIVATE voxnexus-mt ggml)
# 16 KB page alignment for Android 15+ devices with 16 KB pages.
target_link_options(literate_voxnexus_jni PRIVATE "-Wl,-z,max-page-size=16384")

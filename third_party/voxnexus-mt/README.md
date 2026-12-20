# voxnexus-mt engine (prebuilt)

Native translation engine from voxnexus-mt.cpp v0.1.3
(https://github.com/VoxNexusAI/voxnexus-mt.cpp), MIT license, see LICENSE
in this directory. The model weights are not here and never ship in the
APK; VoxNexus-MT-0.6B Q4_0 (346 MiB) is a separate optional download
under the VoxNexus MT Community License 1.0 plus Gemma Terms.

Files copied verbatim from the official release packages
`voxnexus-mt-v0.1.3-android-armeabi-v7a.tar.gz` and
`voxnexus-mt-v0.1.3-android-arm64-v8a.tar.gz` (SHA256SUMS verified
against the release before copying):

- `app/src/main/jniLibs/<abi>/libvoxnexus-mt.so`, `libllama.so`,
  `libggml.so`, `libggml-base.so`, `libc++_shared.so` from `lib/`
- armeabi-v7a: `libggml-cpu.so` from `lib/`
- arm64-v8a: `libggml-cpu-android_*.so` backend variants from `bin/`
  (ggml dlopen()s the best one for the phone at run time, which is why
  the app extracts native libraries with useLegacyPackaging)
- `app/src/main/cpp/voxnexus-mt.h` from `include/`

Not copied: `libllama-common.so` and `libllama-quantize-impl.so`
(only the CLI tools need them), the CLI binaries, headers other than
voxnexus-mt.h.

Requires Android 9 (API 28)+; armeabi-v7a needs NEON + VFPv4.
To update: download the new release packages, verify SHA256SUMS,
replace the files above, bump the version in this file and in
VoxNexusEngine.kt.

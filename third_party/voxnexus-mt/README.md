# voxnexus-mt engine (prebuilt)

Native translation engine from voxnexus-mt.cpp v0.1.3
(https://github.com/VoxNexusAI/voxnexus-mt.cpp), MIT license, see LICENSE
in this directory. The model weights are not here and never ship in the
APK; VoxNexus-MT-0.6B Q4_0 (346 MiB) is a separate optional download
under the VoxNexus MT Community License 1.0 plus Gemma Terms.
Verbatim copies of that license, the Gemma Terms, and the
unmodified NOTICE ship in the APK legal notices at
`app/src/main/assets/licenses/voxnexus/` and are shown in
Bantuan > Tentang Literate > Lisensi VoxNexus & Gemma, with
"Powered by VoxNexus" attribution and the USD 1,000,000
revenue threshold / registration notice. Commercial-use
registration VNCL-MT-000025 was completed on 22 Dec 2026. The app
downloads the byte-identical pinned public mirror and trusts it only
after exact size and SHA-256 verification; no Hugging Face token is
embedded in the client.

Files copied verbatim from the official release packages
`voxnexus-mt-v0.1.3-android-armeabi-v7a.tar.gz` and
`voxnexus-mt-v0.1.3-android-arm64-v8a.tar.gz` (SHA256SUMS verified
against the release before copying):

- `app/src/main/jniLibs/<abi>/libvoxnexus-mt.so`, `libllama.so`,
  `libggml.so`, `libggml-base.so`, `libc++_shared.so` from `lib/`
- armeabi-v7a: `libggml-cpu.so` from `lib/`
- arm64-v8a: `libggml-cpu-android_*.so` backend variants from `bin/`
  (ggml scores each variant against the CPU features and uses the
  best one for the phone at run time)
- `app/src/main/cpp/voxnexus-mt.h` from `include/`

Not copied: `libllama-common.so` and `libllama-quantize-impl.so`
(only the CLI tools need them), the CLI binaries, headers other than
voxnexus-mt.h.

Requires Android 9 (API 28)+; armeabi-v7a needs NEON + VFPv4.
To update: download the new release packages, verify SHA256SUMS,
replace the files above, bump the version in this file and in
VoxNexusEngine.kt, and regenerate `third_party/binary-artifacts.sha256`
(command in `.github/workflows/binary-provenance.yml`) in the same PR —
CI pins every `.so` to that manifest.

## Why all of these ship (decision, 21 Dec 2026 review)

VoxNexus is the chosen main on-device translation module; wiring,
resumable download/import, streaming, and cancel landed after the
spike, with the Galaxy A10s (armeabi-v7a) benchmark in Settings as
the device gate before release. Removing
the .so files was considered and rejected by the owner.

Size, measured 21 Dec 2026: armeabi-v7a 5,564,952 bytes total,
arm64-v8a 12,995,056 bytes (per-ABI split APKs ship only their
own set; the universal APK ships both). The seven arm64
`libggml-cpu-android_*.so` variants are ~6.4 MB of the arm64 set.

Strip/packaging assessment:

- Every .so here is already stripped upstream: no `.symtab` and
  no `.debug_*` sections in any file (checked with readelf), so
  AGP symbol stripping has nothing left to remove.
- `useLegacyPackaging = false` + `extractNativeLibs = false`:
  libraries are stored uncompressed and page-aligned in the APK
  and loaded in place. That costs APK bytes versus compression
  but avoids extracting ~17 MB at install on low-end devices,
  and there is no extracted directory — the JNI shim registers
  the ggml-cpu backends by soname instead (see
  `registerCpuBackends` in `app/src/main/cpp/voxnexus_jni.cpp`).
- No ggml-cpu variant is dropped. The shim registers all seven
  arm64 variants and ggml picks by CPU features; the three
  same-size armv9 variants have distinct hashes (different
  feature builds, not duplicates). Dropping the higher variants
  would still run on the armv8.0 fallback but would silently
  slow translation on armv8.2+/armv9 phones, and there is no
  device benchmark proving that trade is safe. Revisit only
  with per-variant benchmark numbers, not by size alone.

`VoxNexusEngineTest` pins the exact .so set per ABI and that
every ggml-cpu variant is registered in the JNI shim, so a
library cannot silently disappear or be added unregistered.

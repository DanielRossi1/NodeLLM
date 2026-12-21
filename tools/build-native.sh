#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR" build/native-libs/arm64-v8a
python3 tools/fetch-quickjs.py
# Silero VAD for speech-to-text: fetched and checked against its pin, then packaged as an APK asset (stt/, see AndroidSpeechVad).
python3 -I tools/fetch-stt-vad.py --out build/android-assets/stt
python3 tools/fetch-opencl.py
bash tools/prepare-micropython.sh
llama_source=$(bash tools/llama-source.sh)
ndk_version=$(python3 -c 'import json; print(json.load(open(".tools/manifest.json"))["ndk"]["version"])')
ndk="${NODELLM_NDK_HOME:-$PWD/.tools/android-sdk/ndk/$ndk_version}"
# OpenCL link stub: the Khronos ICD loader, built only so libggml-opencl.so links. It is never packaged; at run time the
# phone's vendor libOpenCL.so answers (AndroidManifest uses-native-library, android:required="false").
opencl_version=$(sed -n 's/^OPENCL_VERSION=v//p' tools/ci/pins.env)
opencl_headers="$PWD/.tools/opencl/OpenCL-Headers-$opencl_version"
opencl_loader="$PWD/.tools/opencl/OpenCL-ICD-Loader-$opencl_version"
# The host make is pinned explicitly: CMake otherwise probes for gmake, which may be absent (e.g. /usr/bin/make only).
host_make="$(command -v make || true)"
[[ -n "$host_make" ]] || { echo "build-native: 'make' non trovato nel PATH host" >&2; exit 1; }
path_remap="-ffile-prefix-map=$PWD=. -fdebug-prefix-map=$PWD=."  # repository root -> "." (no absolute paths in binaries)
cmake -S "$opencl_loader" -B build/opencl-icd -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release -DOPENCL_ICD_LOADER_HEADERS_DIR="$opencl_headers" -DBUILD_TESTING=OFF -DCMAKE_C_FLAGS="$path_remap" -DCMAKE_CXX_FLAGS="$path_remap" >/dev/null
cmake --build build/opencl-icd --parallel "${BUILD_JOBS:-4}" --target OpenCL >/dev/null
# stable-diffusion.cpp standalone build (own vendored ggml; see native/CMakeLists.txt). CPU NEON + OpenCL.
sd_source="$PWD/.tools/stable-diffusion.cpp"
[[ -f "$sd_source/CMakeLists.txt" && -f "$sd_source/ggml/CMakeLists.txt" ]] || { echo "build-native: stable-diffusion.cpp not fetched; run tools/ci/bootstrap.sh" >&2; exit 1; }
cmake -S "$sd_source" -B build/stable-diffusion -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_C_FLAGS="-D_POSIX_C_SOURCE=200809L -D_DEFAULT_SOURCE $path_remap" -DCMAKE_CXX_FLAGS="-D_POSIX_C_SOURCE=200809L -D_DEFAULT_SOURCE $path_remap" \
  -DSD_BUILD_EXAMPLES=OFF -DSD_OPENSSL=OFF -DSD_WEBP=OFF -DSD_WEBM=OFF -DSD_BUILD_PCH=OFF -DSD_OPENCL=ON \
  -DGGML_OPENMP=OFF -DGGML_OPENCL_TARGET_VERSION=200 -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 -DOpenCL_INCLUDE_DIR="$opencl_headers" -DOpenCL_LIBRARY="$PWD/build/opencl-icd/libOpenCL.so" >/dev/null
cmake --build build/stable-diffusion --parallel "${BUILD_JOBS:-4}" --target stable-diffusion >/dev/null
cmake -S native -B build/native \
  -DSD_SOURCE_DIR="$sd_source" -DSD_BUILD_DIR="$PWD/build/stable-diffusion" \
  -DOpenCL_INCLUDE_DIR="$opencl_headers" -DOpenCL_LIBRARY="$PWD/build/opencl-icd/libOpenCL.so" \
  -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_SOURCE_DIR="$llama_source" \
  -DQUICKJS_SOURCE_DIR="$PWD/.tools/quickjs-2026-06-04" \
  -DMICROPYTHON_EMBED_DIR="$PWD/build/micropython-embed/source" \
  -DNODE_REUSE_CONTEXT="${REUSE_CONTEXT:-ON}"
# "all" also builds every ggml-cpu variant, which nothing links to directly.
cmake --build build/native --parallel "${BUILD_JOBS:-4}"
out=build/native-libs/arm64-v8a
rm -f "$out"/libllama.so "$out"/libmtmd.so "$out"/libggml*.so "$out"/libc++_shared.so
cp build/native/bin/libllama.so build/native/bin/libmtmd.so build/native/bin/libggml.so build/native/bin/libggml-base.so build/native/bin/libggml-cpu-*.so build/native/bin/libggml-opencl.so "$out"/
cp "$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$out"/
cp build/native/libnodellm.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_sandbox.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_python.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_lua.so build/native/libnodellm_sqlite.so build/native-libs/arm64-v8a/
cp build/native/libnodellm-sd.so build/native-libs/arm64-v8a/
bash tools/build-stt.sh android  # whisper.cpp speech-to-text: libnodellm-stt.so, own ggml (native/stt)
bash tools/build-speech-onnx.sh android  # sherpa-onnx + ONNX Runtime text-to-speech: libnodellm-speech.so (native/speech-onnx)
# Executable packaged as a lib*.so: the APK extracts it to nativeLibraryDir (debug run-as bench).
cp build/native/libstorage-bench.so build/native-libs/arm64-v8a/

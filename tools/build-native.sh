#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR" build/native-libs/arm64-v8a
python3 tools/fetch-quickjs.py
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
cmake -S "$opencl_loader" -B build/opencl-icd -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release -DOPENCL_ICD_LOADER_HEADERS_DIR="$opencl_headers" -DBUILD_TESTING=OFF >/dev/null
cmake --build build/opencl-icd --parallel "${BUILD_JOBS:-4}" --target OpenCL >/dev/null
cmake -S native -B build/native \
  -DOpenCL_INCLUDE_DIR="$opencl_headers" -DOpenCL_LIBRARY="$PWD/build/opencl-icd/libOpenCL.so" \
  -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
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
# Executable packaged as a lib*.so: the APK extracts it to nativeLibraryDir (debug run-as bench).
cp build/native/libstorage-bench.so build/native-libs/arm64-v8a/

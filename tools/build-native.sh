#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR" build/native-libs/arm64-v8a
python3 tools/fetch-quickjs.py
bash tools/prepare-micropython.sh
llama_source=$(bash tools/llama-source.sh)
ndk_version=$(python3 -c 'import json; print(json.load(open(".tools/manifest.json"))["ndk"]["version"])')
ndk="${NODELLM_NDK_HOME:-$PWD/.tools/android-sdk/ndk/$ndk_version}"
# The host make is pinned explicitly: CMake otherwise probes for gmake, which may be absent (e.g. /usr/bin/make only).
host_make="$(command -v make || true)"
[[ -n "$host_make" ]] || { echo "build-native: 'make' non trovato nel PATH host" >&2; exit 1; }
cmake -S native -B build/native \
  -DCMAKE_MAKE_PROGRAM="$host_make" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_SOURCE_DIR="$llama_source" \
  -DQUICKJS_SOURCE_DIR="$PWD/.tools/quickjs-2026-06-04" \
  -DMICROPYTHON_EMBED_DIR="$PWD/build/micropython-embed/source" \
  -DNODE_REUSE_CONTEXT="${REUSE_CONTEXT:-ON}"
# "all" also builds every ggml-cpu variant, which nothing links to directly.
cmake --build build/native --parallel "${BUILD_JOBS:-4}"
out=build/native-libs/arm64-v8a
rm -f "$out"/libllama.so "$out"/libggml*.so "$out"/libc++_shared.so
cp build/native/bin/libllama.so build/native/bin/libggml.so build/native/bin/libggml-base.so build/native/bin/libggml-cpu-*.so "$out"/
cp "$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$out"/
cp build/native/libnodellm.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_sandbox.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_python.so build/native-libs/arm64-v8a/
cp build/native/libnodellm_lua.so build/native/libnodellm_sqlite.so build/native-libs/arm64-v8a/
# Executable packaged as a lib*.so: the APK extracts it to nativeLibraryDir (debug run-as bench).
cp build/native/libstorage-bench.so build/native-libs/arm64-v8a/

#!/usr/bin/env bash
# Builds libnodellm-stt (whisper.cpp speech-to-text, CPU only): `tools/build-stt.sh host` or `tools/build-stt.sh android`.
# Output: build/stt-host/libnodellm-stt.so or build/native-libs/arm64-v8a/libnodellm-stt.so. Source: .tools/whisper.cpp
# (tools/ci/bootstrap.sh). The Android build runs from tools/build-native.sh; the host build serves the smoke check.
set -euo pipefail
cd "$(dirname "$0")/.."
target="${1:?usage: build-stt.sh host|android}"
export TMPDIR="$PWD/build/tmp"; mkdir -p "$TMPDIR"
source=${NODELLM_WHISPER_SOURCE:-$PWD/.tools/whisper.cpp}
[[ -f "$source/CMakeLists.txt" && -f "$source/ggml/CMakeLists.txt" ]] || { echo "build-stt: whisper.cpp not fetched; run tools/ci/bootstrap.sh" >&2; exit 1; }
host_make="$(command -v make || true)"; [[ -n "$host_make" ]] || { echo "build-stt: make not found" >&2; exit 1; }
path_remap="-ffile-prefix-map=$PWD=. -fdebug-prefix-map=$PWD=."
jobs="${BUILD_JOBS:-4}"
case "$target" in
  host)
    source tools/repo-jdk.sh
    java_home="$(dirname "$(dirname "$(readlink -f "$(command -v javac || command -v java)")")")"
    cmake -S native/stt -B build/stt-host -DCMAKE_BUILD_TYPE=Release -DWHISPER_SOURCE_DIR="$source" \
      -DJNI_INCLUDE_DIRS="$java_home/include;$java_home/include/linux" >/dev/null
    cmake --build build/stt-host --parallel "$jobs" --target nodellm_stt
    "${CXX:-c++}" -std=c++17 -O1 -pthread native/stt/cancel_epoch_test.cpp -o build/stt-host/cancel_epoch_test
    build/stt-host/cancel_epoch_test
    "${CXX:-c++}" -std=c++17 -O1 native/stt/audio_ctx_test.cpp -o build/stt-host/audio_ctx_test
    build/stt-host/audio_ctx_test
    "${CXX:-c++}" -std=c++17 -O1 native/stt/repetition_test.cpp -o build/stt-host/repetition_test
    build/stt-host/repetition_test
    echo "built: build/stt-host/libnodellm-stt.so" ;;
  android)
    ndk_version=$(python3 -c 'import json; print(json.load(open(".tools/manifest.json"))["ndk"]["version"])')
    ndk="${NODELLM_NDK_HOME:-$PWD/.tools/android-sdk/ndk/$ndk_version}"
    cmake -S native/stt -B build/stt-android -DCMAKE_MAKE_PROGRAM="$host_make" -DWHISPER_SOURCE_DIR="$source" \
      -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
      -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_C_FLAGS="-D_POSIX_C_SOURCE=200809L -D_DEFAULT_SOURCE" -DCMAKE_CXX_FLAGS="-D_POSIX_C_SOURCE=200809L -D_DEFAULT_SOURCE" \
      -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 >/dev/null
    cmake --build build/stt-android --parallel "$jobs" --target nodellm_stt
    mkdir -p build/native-libs/arm64-v8a
    cp build/stt-android/libnodellm-stt.so build/native-libs/arm64-v8a/
    echo "built: build/native-libs/arm64-v8a/libnodellm-stt.so" ;;
  *) echo "usage: build-stt.sh host|android" >&2; exit 2 ;;
esac

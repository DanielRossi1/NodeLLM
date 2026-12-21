#!/usr/bin/env bash
# Builds libnodellm-speech (sherpa-onnx C API + ONNX Runtime, CPU only, with the first-party TTS engine and JNI layer): `tools/build-speech-onnx.sh host|android`.
# Source: .tools/sherpa-onnx (v2.0.4, commit and sha256 in tools/ci/pins.env). Output: build/speech-onnx/<target>/libnodellm-speech.so.
# Offline ASR, offline TTS and VAD only; no binaries, no PortAudio, no websocket, no diarization. The Android build is also
# copied, stripped, to build/native-libs/arm64-v8a (packaged by Gradle). Serialize with build/.agent-check.lock when other builds run.
set -euo pipefail
cd "$(dirname "$0")/.."
target="${1:?usage: build-speech-onnx.sh host|android}"
export TMPDIR="$PWD/build/tmp"; mkdir -p "$TMPDIR"
source=${NODELLM_SHERPA_SOURCE:-$PWD/.tools/sherpa-onnx}
source tools/ci/pins.env
if [[ ! -f "$source/CMakeLists.txt" ]]; then
  archive="$PWD/.tools/archives/sherpa-onnx-$SHERPA_ONNX_COMMIT.tar.gz"; mkdir -p "$PWD/.tools/archives"
  [[ -f "$archive" ]] || curl -fsSL -o "$archive" "https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/$SHERPA_ONNX_COMMIT"
  echo "$SHERPA_ONNX_TGZ_SHA256  $archive" | sha256sum -c - >/dev/null || { echo "build-speech-onnx: sherpa-onnx checksum mismatch" >&2; exit 1; }
  mkdir -p "$source"; tar -xzf "$archive" -C "$source" --strip-components=1
fi
out="$PWD/build/speech-onnx/$target"; mkdir -p "$out/sherpa"
jobs="${BUILD_JOBS:-6}"
common=(-DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DSHERPA_ONNX_ENABLE_BINARY=OFF -DSHERPA_ONNX_ENABLE_PORTAUDIO=OFF
  -DSHERPA_ONNX_ENABLE_WEBSOCKET=OFF -DSHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF -DSHERPA_ONNX_ENABLE_TESTS=OFF
  -DSHERPA_ONNX_ENABLE_PYTHON=OFF -DSHERPA_ONNX_ENABLE_JNI=OFF -DSHERPA_ONNX_ENABLE_C_API=ON -DSHERPA_ONNX_ENABLE_TTS=ON
  -DSHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON
  -DSHERPA_ONNX_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE=OFF
  "-DCMAKE_C_FLAGS=-ffile-prefix-map=$PWD=. -fdebug-prefix-map=$PWD=." "-DCMAKE_CXX_FLAGS=-ffile-prefix-map=$PWD=. -fdebug-prefix-map=$PWD=.")
case "$target" in
  host)
    # Host: the official Microsoft ONNX Runtime 1.28.2 shared library (MIT). The static ORT that sherpa-onnx fetches was built with
    # GCC 11 and crashes in std::regex when mixed with a current libstdc++ (observed with GCC 16), so the host links the official
    # shared build; Android uses sherpa's static NDK build, where no libstdc++ is involved.
    ort_version=$ONNXRUNTIME_VERSION; ort_sha256=$ONNXRUNTIME_LINUX_X64_SHA256
    ort_dir="$PWD/build/speech-onnx/downloads/ort-official"
    if [[ ! -f "$ort_dir/lib/libonnxruntime.so" ]]; then
      mkdir -p "$ort_dir"; archive="$PWD/build/speech-onnx/downloads/onnxruntime-linux-x64-$ort_version.tgz"
      curl -fsSL -o "$archive" "https://github.com/microsoft/onnxruntime/releases/download/v$ort_version/onnxruntime-linux-x64-$ort_version.tgz"
      echo "$ort_sha256  $archive" | sha256sum -c - >/dev/null || { echo "build-speech-onnx: onnxruntime checksum mismatch" >&2; exit 1; }
      tar -xzf "$archive" -C "$ort_dir" --strip-components=1
    fi
    export SHERPA_ONNXRUNTIME_LIB_DIR="$ort_dir/lib" SHERPA_ONNXRUNTIME_INCLUDE_DIR="$ort_dir/include"
    common=("${common[@]/-DSHERPA_ONNX_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE=OFF/-DSHERPA_ONNX_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE=ON}")
    source tools/repo-jdk.sh
    java_home="$(dirname "$(dirname "$(readlink -f "$(command -v javac || command -v java)")")")"
    extra=(); lib_extra=(-DORT_SHARED_DIR="$ort_dir/lib" "-DJNI_INCLUDE_DIRS=$java_home/include;$java_home/include/linux") ;;
  android)
    ndk_version=$(python3 -c 'import json; print(json.load(open(".tools/manifest.json"))["ndk"]["version"])')
    ndk="${NODELLM_NDK_HOME:-$PWD/.tools/android-sdk/ndk/$ndk_version}"
    extra=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28
      -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DANDROID_STL=c++_static -DCMAKE_MAKE_PROGRAM="$(command -v make)"); lib_extra=("-DJNI_INCLUDE_DIRS=$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include") ;;
  *) echo "usage: build-speech-onnx.sh host|android" >&2; exit 2 ;;
esac
cmake -S "$source" -B "$out/sherpa" "${common[@]}" "${extra[@]}" >"$out/sherpa-configure.log" 2>&1
cmake --build "$out/sherpa" --parallel "$jobs" >"$out/sherpa-build.log" 2>&1
cmake -S native/speech-onnx -B "$out/lib" -DCMAKE_BUILD_TYPE=Release -DSHERPA_BUILD_DIR="$out/sherpa" -DSHERPA_SOURCE_DIR="$source" "${extra[@]}" "${lib_extra[@]}" >/dev/null
cmake --build "$out/lib" --parallel "$jobs"
cp "$out/lib/libnodellm-speech.so" "$out/"
if [[ $target == host ]]; then cp -a "$ort_dir"/lib/libonnxruntime.so* "$out/"
else
  # The unstripped library carries the debug info of the static ONNX Runtime (hundreds of MB); the APK gets the stripped one.
  strip_tool="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
  "$strip_tool" --strip-unneeded -o "$out/libnodellm-speech.stripped.so" "$out/libnodellm-speech.so"
  mkdir -p build/native-libs/arm64-v8a; cp "$out/libnodellm-speech.stripped.so" build/native-libs/arm64-v8a/libnodellm-speech.so
fi
echo "built: $out/libnodellm-speech.so"

#!/usr/bin/env bash
# Fetches every external source at its pinned version into $NODELLM_TOOLS_DIR (default: .tools).
# Verification: llama.cpp and QuickJS by archive sha256, MicroPython by commit, NDK by sdkmanager (see docs/build-ci.md).
# Lua and SQLite are vendored in native/third_party and need no fetch.
set -euo pipefail
cd "$(dirname "$0")/../.."
source tools/ci/lib.sh
source tools/ci/pins.env
tools_dir="${NODELLM_TOOLS_DIR:-$PWD/.tools}"
archives="$tools_dir/archives"
mkdir -p "$archives"

# llama.cpp: GitHub archive of the pinned commit, extracted to <tools>/llama.cpp.
llama_archive="$archives/llama-$LLAMA_COMMIT.zip"
fetch_verified "$LLAMA_REPO/$LLAMA_COMMIT" "$llama_archive" "$LLAMA_ZIP_SHA256"
if [[ ! -f "$tools_dir/llama.cpp/CMakeLists.txt" ]]; then
  stage="$tools_dir/llama-stage"; rm -rf "$stage"; mkdir -p "$stage"
  unzip -q "$llama_archive" -d "$stage"
  mv "$stage"/llama.cpp-* "$tools_dir/llama.cpp"; rm -rf "$stage"
fi

# stable-diffusion.cpp: GitHub archive of the pinned commit, plus its ggml submodule pin
# (codeload zips do not include submodule contents), extracted to <tools>/stable-diffusion.cpp.
sd_archive="$archives/stable-diffusion-$SDCPP_COMMIT.zip"
fetch_verified "$SDCPP_REPO/$SDCPP_COMMIT" "$sd_archive" "$SDCPP_ZIP_SHA256"
if [[ ! -f "$tools_dir/stable-diffusion.cpp/CMakeLists.txt" ]]; then
  stage="$tools_dir/stable-diffusion-stage"; rm -rf "$stage"; mkdir -p "$stage"
  unzip -q "$sd_archive" -d "$stage"
  mv "$stage"/stable-diffusion.cpp-* "$tools_dir/stable-diffusion.cpp"; rm -rf "$stage"
fi
sd_ggml_archive="$archives/stable-diffusion-ggml-$SD_GGML_COMMIT.zip"
fetch_verified "https://codeload.github.com/leejet/ggml/zip/$SD_GGML_COMMIT" "$sd_ggml_archive" "$SD_GGML_ZIP_SHA256"
if [[ ! -f "$tools_dir/stable-diffusion.cpp/ggml/CMakeLists.txt" ]]; then
  stage="$tools_dir/stable-diffusion-ggml-stage"; rm -rf "$stage"; mkdir -p "$stage"
  unzip -q "$sd_ggml_archive" -d "$stage"
  rm -rf "$tools_dir/stable-diffusion.cpp/ggml"; mkdir -p "$tools_dir/stable-diffusion.cpp/ggml"
  mv "$stage"/ggml-*/* "$tools_dir/stable-diffusion.cpp/ggml/"; rm -rf "$stage"
fi

# whisper.cpp (speech-to-text): GitHub archive of the pinned release commit; it vendors its own ggml. Extracted to <tools>/whisper.cpp.
whisper_archive="$archives/whisper-$WHISPER_COMMIT.zip"
fetch_verified "$WHISPER_REPO/$WHISPER_COMMIT" "$whisper_archive" "$WHISPER_ZIP_SHA256"
if [[ ! -f "$tools_dir/whisper.cpp/CMakeLists.txt" ]]; then
  stage="$tools_dir/whisper-stage"; rm -rf "$stage"; mkdir -p "$stage"
  unzip -q "$whisper_archive" -d "$stage"
  mv "$stage"/whisper.cpp-* "$tools_dir/whisper.cpp"; rm -rf "$stage"
fi

# QuickJS: official release archive, extracted to <tools>/quickjs-<version>.
quickjs_archive="$archives/quickjs-$QUICKJS_VERSION.tar.xz"
fetch_verified "https://bellard.org/quickjs/quickjs-$QUICKJS_VERSION.tar.xz" "$quickjs_archive" "$QUICKJS_SHA256"
if [[ ! -d "$tools_dir/quickjs-$QUICKJS_VERSION" ]]; then
  tar -xJf "$quickjs_archive" -C "$tools_dir"
fi

# MicroPython: shallow fetch of the tag object, then the commit pin must match exactly.
micropython="$tools_dir/micropython"
if [[ ! -d "$micropython/.git" ]]; then
  rm -rf "$micropython"; mkdir -p "$micropython"
  git -C "$micropython" init --quiet
  git -C "$micropython" remote add origin "$MICROPYTHON_REPO"
fi
if [[ "$(git -C "$micropython" rev-parse --verify --quiet HEAD || true)" != "$MICROPYTHON_COMMIT" ]]; then
  git -C "$micropython" fetch --quiet --depth 1 origin "$MICROPYTHON_COMMIT"
  git -C "$micropython" checkout --quiet --detach FETCH_HEAD
fi
[[ "$(git -C "$micropython" rev-parse HEAD)" == "$MICROPYTHON_COMMIT" ]] || { echo "MicroPython commit mismatch" >&2; exit 1; }
echo "Verified commit: MicroPython $MICROPYTHON_TAG ($MICROPYTHON_COMMIT)"

# Manifest read by tools/llama_pin_checks.py and llama-source.sh (same shape as the local .tools/manifest.json).
printf '{\n  "ndk": {\n    "version": "%s",\n    "sha1": "%s"\n  },\n  "llama.cpp": {\n    "commit": "%s",\n    "sha256": "%s"\n  }\n}\n' \
  "$NDK_VERSION" "$NDK_SHA1" "$LLAMA_COMMIT" "$LLAMA_ZIP_SHA256" > "$tools_dir/manifest.json"

# CI only: the JDK and Android SDK come from the runner. Scripts that hard-code .tools/jdk
# (tools/jni_symbol_check.py reads javap there) get a symlink to the provisioned JDK.
if [[ -n "${NODELLM_JAVA_HOME:-}" && ! -e "$tools_dir/jdk" ]]; then
  ln -s "$NODELLM_JAVA_HOME" "$tools_dir/jdk"
fi
echo "Bootstrap complete: $tools_dir"

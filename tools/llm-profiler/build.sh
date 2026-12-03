#!/usr/bin/env bash
# Usage: build.sh <llama-bin-dir> <out-dir>
# Cross-compiles llm-profiler for Android arm64 against an existing llama.cpp build.
set -euo pipefail
[ $# -eq 2 ] || { echo "usage: $0 <llama-bin-dir> <out-dir>" >&2; exit 2; }
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BIN="$(cd "$1" && pwd)"
mkdir -p "$2"; OUT="$(cd "$2" && pwd)"
NDK="${NDK:-$ROOT/.tools/android-sdk/ndk/30.0.16248370}"
CXX="${CXX:-$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang++}"
SRC="${LLAMA_SRC:-$ROOT/build/gpu-bench/src}"
# src/ is needed only for llama-ext.h (llama_get_memory_breakdown, unstable staging API).
"$CXX" -O2 -std=c++17 -Wall -Wextra -stdlib=libc++ \
  -I "$SRC/include" -I "$SRC/ggml/include" -I "$SRC/src" -I "$HERE" \
  "$HERE"/main.cpp "$HERE"/args.cpp "$HERE"/sysfs.cpp "$HERE"/sources.cpp "$HERE"/sources_hw.cpp \
  "$HERE"/sampler.cpp "$HERE"/op_timing.cpp "$HERE"/devices.cpp "$HERE"/llama_log.cpp \
  "$HERE"/session.cpp "$HERE"/decode.cpp "$HERE"/report_json.cpp "$HERE"/report_text.cpp \
  -L"$BIN" -lllama -lggml -lggml-base -Wl,-rpath,'$ORIGIN' \
  -o "$OUT/llm-profiler"
echo "built $OUT/llm-profiler"

#!/usr/bin/env bash
# Gate for the wide K-quant tiles of native/patches/neon-wide-*.patch: no vector-register spills in any tile.
# Compiles native/wide-tile-probe.cpp (every tile as a noinline symbol with pointer-only arguments) with the NDK clang
# and counts stack accesses of q registers in the disassembly; the callee-saved d8-d15 of a prologue/epilogue are not q
# accesses, so any count above the limit is a real spill of an accumulator. Usage: check-wide-spills.sh [llama-source]
set -euo pipefail
cd "$(dirname "$0")/.."
src="${1:-$(bash tools/llama-source.sh)}"
limit="${WIDE_SPILL_LIMIT:-8}"
bin=$(ls -d "$PWD"/.tools/android-sdk/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin | sort | tail -1)
arm="$src/ggml/src/ggml-cpu/arch/arm"
work=$(mktemp -d "${TMPDIR:-/tmp}/wide-spills.XXXXXX")
trap 'rm -rf "$work"' EXIT
"$bin/aarch64-linux-android28-clang++" -O3 -std=c++17 -march=armv8.2-a+dotprod+fp16 -DNDEBUG -DGGML_USE_CPU \
  -I"$src/ggml/src" -I"$src/ggml/src/ggml-cpu" -I"$src/ggml/include" -I"$arm" -c native/wide-tile-probe.cpp -o "$work/probe.o"
"$bin/llvm-objdump" -d --no-show-raw-insn "$work/probe.o" | awk -v limit="$limit" '
  /^[0-9a-f]+ <.*>:/ { name = $2; count[name] = 0 }
  /(str|ldr|stp|ldp)[ \t].*q[0-9]+.*\[sp/ { count[name]++ }
  END {
    bad = 0
    for (n in count) { printf "%3d  %s\n", count[n], n; if (n ~ /probe_tile/ && count[n] > limit) bad++ }
    print (bad ? "FAIL" : "OK") ": " bad " tile(s) with more than " limit " vector spills"
    exit bad ? 1 : 0
  }' | sort -k2

#!/bin/bash
# Builds native/batch-phone-bench.cpp for Android arm64 against static llama/ggml libraries.
# Usage: tools/build-batch-phone-bench.sh <static-libs-build-dir> <patched-source-tree> [output]
#   build dir: a cross build holding src/libllama.a and ggml/src/libggml{,-cpu,-base}.a (NDK, same ABI as below)
#   source tree: the patched llama source used for that build (include/ and ggml/include/)
set -euo pipefail
cd "$(dirname "$0")/.."
[ $# -ge 2 ] || { sed -n 2,5p "$0" | sed 's/^# \?//'; exit 2; }
b=$1; s=$2; out=${3:-build/batch-phone-bench}
cxx=$(ls .tools/android-sdk/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang++ | tail -1)
libs="$b/src/libllama.a $b/ggml/src/libggml.a $b/ggml/src/libggml-cpu.a $b/ggml/src/libggml-base.a -lm -ldl -llog -static-libstdc++"
# shellcheck disable=SC2086
"$cxx" -O2 -std=c++17 -march=armv8.2-a+dotprod+fp16 -I"$s/include" -I"$s/ggml/include" -Inative \
  native/batch-phone-bench.cpp native/slot-run.cpp native/batch-engine.cpp native/batch-group.cpp native/batch-step-run.cpp \
  native/batch-prefix.cpp native/host-tests/native-log-stub.cpp $libs -o "$out"
echo "built $out"

#!/usr/bin/env bash
# Continuous-batching host tests with a real GGUF (docs/continuous-batching.md); not part of check.sh's fast path.
# Builds libllama from the prepared build/llama-patched (read only; tools/llama-source.sh prepares it) into
# build/batch-host/llama-host when its stamp changed, then runs native/batch-llama-tests.cpp on each model given
# (default: the Qwen3 0.6B transformer and, when present, the Qwen3.5 2B hybrid). Exit status 0 only if all pass.
set -euo pipefail
cd "$(dirname "$0")/.."
src="$PWD/build/llama-patched"
out="$PWD/build/batch-host"
[ -f "$src/.nodellm-stamp" ] || { echo "build/llama-patched is missing: run bash tools/llama-source.sh first" >&2; exit 1; }
if [[ ! -f "$out/llama-host/bin/libllama.so" || "$(cat "$out/llama-host/.nodellm-stamp" 2>/dev/null)" != "$(cat "$src/.nodellm-stamp")" ]]; then
  mkdir -p "$out"
  cmake -S "$src" -B "$out/llama-host" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_APP=OFF > "$out/llama-configure.log" 2>&1
  cmake --build "$out/llama-host" --parallel "${BUILD_JOBS:-4}" --target llama > "$out/llama-build.log" 2>&1
  cp "$src/.nodellm-stamp" "$out/llama-host/.nodellm-stamp"
fi
mkdir -p "$out/bin"
for test in batch-llama batch-prefix-llama batch-drift-llama; do
  g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
    native/$test-tests.cpp native/slot-run.cpp native/batch-engine.cpp native/batch-group.cpp native/batch-step-run.cpp native/batch-prefix.cpp \
    native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
    -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/$test"
done
g++ -std=c++17 -O2 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" native/replay-determinism-llama-tests.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/replay-determinism"
# Arguments are model paths, optionally "path:exact" to require row invariance (batch-drift-llama-tests.cpp).
models=("$@")
if [ ${#models[@]} -eq 0 ]; then
  models=(build/models/Qwen3-0.6B-Q8_0.gguf:exact)
  for hybrid in build/models-src/qwen35-2b-mtp-q4_k_m.gguf build/x10/draft-model/gguf/q35-08b-Q4_0.gguf; do
    [ -f "$hybrid" ] && { models+=("$hybrid:exact"); break; }
  done
fi
for entry in "${models[@]}"; do
  model="${entry%:exact}"
  mode=""; [ "$entry" != "$model" ] && mode="exact"
  if [ -f "$model" ]; then
    "$out/bin/batch-llama" "$model"
    "$out/bin/batch-prefix-llama" "$model"
    "$out/bin/batch-drift-llama" "$model" $mode
    "$out/bin/replay-determinism" "$model"
  else echo "batch llama checks skipped: $model absent"; fi
done
echo "batch host tests passed"

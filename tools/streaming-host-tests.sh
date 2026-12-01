#!/usr/bin/env bash
# Host tests for weight streaming that need the patched llama.cpp shared library (not part of check.sh's fast path).
# Builds libllama from build/llama-patched into build/streaming-v3/llama-host (once), then runs the equivalence test:
# streamed logits must equal the mmap-resident logits bit for bit. Also builds the sequential storage benchmark.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$PWD/.tools/jdk/bin:$PWD/.tools/node/bin:$PATH"
out="$PWD/build/streaming-v3"
bash tools/llama-source.sh >/dev/null
src="$PWD/build/llama-patched"
if [[ ! -f "$out/llama-host/bin/libllama.so" ]]; then
  cmake -S "$src" -B "$out/llama-host" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_APP=OFF > "$out/llama-configure.log" 2>&1
  cmake --build "$out/llama-host" --parallel "${BUILD_JOBS:-4}" --target llama > "$out/llama-build.log" 2>&1
fi
mkdir -p "$out/bin" build/native-tests
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/streaming-equivalence-tests.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp \
  native/stream-weights.cpp native/streaming-gguf.cpp native/streaming-callback.cpp native/streaming-setup.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/streaming-equivalence"
"$out/bin/streaming-equivalence"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/streaming-moe-tests.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp \
  native/stream-weights.cpp native/streaming-gguf.cpp native/page-faults.cpp native/decode-meter.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/streaming-moe"
"$out/bin/streaming-moe"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/step-checkpoint-llama-tests.cpp native/prefix-snapshot-llama.cpp native/prefix-snapshot-file.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/step-checkpoint-llama"
"$out/bin/step-checkpoint-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/step-checkpoint-turn-llama-tests.cpp native/step-checkpoint.hpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/step-checkpoint-turn-llama"
"$out/bin/step-checkpoint-turn-llama" build/models/Qwen3-0.6B-Q8_0.gguf native/step-checkpoint-fixtures/qwen3-turns.txt
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/prefix-snapshot-llama-tests.cpp native/prefix-snapshot-llama.cpp native/prefix-snapshot-file.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/prefix-snapshot-llama"
"$out/bin/prefix-snapshot-llama"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/load-mode-tests.cpp -o "$out/bin/load-mode"
"$out/bin/load-mode"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-ubatch-tests.cpp -o "$out/bin/stream-ubatch"
"$out/bin/stream-ubatch"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/storage-bench.cpp -o "$out/bin/storage-bench"
echo "streaming host tests passed"

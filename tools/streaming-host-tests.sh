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
if [[ ! -f "$out/llama-host/bin/libllama.so" || "$(cat "$out/llama-host/.nodellm-stamp" 2>/dev/null)" != "$(cat "$src/.nodellm-stamp")" ]]; then
  cmake -S "$src" -B "$out/llama-host" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_APP=OFF > "$out/llama-configure.log" 2>&1
  cmake --build "$out/llama-host" --parallel "${BUILD_JOBS:-4}" --target llama > "$out/llama-build.log" 2>&1
  cp "$src/.nodellm-stamp" "$out/llama-host/.nodellm-stamp"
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
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/output-cap-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/output-cap-llama"
"$out/bin/output-cap-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/two-pass-head-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/two-pass-head-llama"
"$out/bin/two-pass-head-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/speculative-llama-tests.cpp native/speculative-decoder.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp native/stream-plan.cpp \
  native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp native/page-faults.cpp \
  native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/speculative-llama"
"$out/bin/speculative-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/mtp-draft-llama-tests.cpp native/mtp-draft.cpp native/speculative-decoder.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp \
  native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp \
  native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml \
  -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/mtp-draft-llama"
# Qwen3.5 with its MTP block (NextN drafts); the binary prints a skip line when the GGUF is absent or has no MTP block.
"$out/bin/mtp-draft-llama" "${MTP_GGUF:-build/models-src/qwen35-2b-mtp-q4_k_m.gguf}"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/draft-model-llama-tests.cpp native/draft-model.cpp native/speculative-decoder.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp \
  native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp \
  native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml \
  -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/draft-model-llama"
# Draft model (same vocabulary as the target, native/draft-model.hpp): attention-only pair, then the Qwen3.5 hybrid pair
# (skipped when the GGUFs are absent; the 0.8B drafter is converted per build/x10/draft-model/REPORT.md).
"$out/bin/draft-model-llama" build/models/Qwen3-0.6B-Q8_0.gguf build/models/Qwen3-0.6B-Q8_0.gguf
"$out/bin/draft-model-llama" "${MTP_GGUF:-build/models-src/qwen35-2b-mtp-q4_k_m.gguf}" "${DRAFT_GGUF:-build/x10/draft-model/gguf/q35-08b-Q4_0.gguf}" build/models/Qwen3-0.6B-Q8_0.gguf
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

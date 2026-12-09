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
  native/stream-weights.cpp native/streaming-gguf.cpp native/streaming-callback.cpp native/streaming-setup.cpp native/page-faults.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/streaming-equivalence"
"$out/bin/streaming-equivalence"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/streaming-guard-tests.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp \
  native/stream-weights.cpp native/streaming-gguf.cpp native/streaming-callback.cpp native/streaming-setup.cpp \
  native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp \
  -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/streaming-guard"
"$out/bin/streaming-guard"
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
g++ -std=c++17 -O2 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/sampling-direct-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/sampling-direct"
"$out/bin/sampling-direct"
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/prompt-batch-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/prompt-batch-llama"
"$out/bin/prompt-batch-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/src" -I "$src/include" -I "$src/ggml/include" \
  native/unload-pages-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/unload-pages"
"$out/bin/unload-pages"
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/kv-clear-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/kv-clear-llama"
"$out/bin/kv-clear-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/include" -I "$src/ggml/include" \
  native/two-pass-head-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/two-pass-head-llama"
"$out/bin/two-pass-head-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$src/src" -I "$src/include" -I "$src/ggml/include" \
  native/two-pass-head-ops-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/two-pass-head-ops"
"$out/bin/two-pass-head-ops"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/speculative-llama-tests.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp native/speculative-draft.cpp native/grammar-drafter.cpp native/grammar-after-sampling.cpp native/grammar-vocab.cpp native/stream-plan.cpp \
  native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp native/page-faults.cpp \
  native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/speculative-llama"
"$out/bin/speculative-llama" build/models/Qwen3-0.6B-Q8_0.gguf
# Speculation over block-streamed weights (p-stream): streamed greedy speculative == mmap greedy, dense model.
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" \
  native/speculative-streamed-llama-tests.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/speculative-draft.cpp \
  native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp native/grammar-drafter.cpp native/grammar-after-sampling.cpp \
  native/grammar-vocab.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp \
  native/streaming-gguf.cpp native/streaming-callback.cpp native/streaming-setup.cpp native/page-faults.cpp native/decode-meter.cpp \
  native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" \
  -o "$out/bin/speculative-streamed-llama"
"$out/bin/speculative-streamed-llama" build/models/Qwen3-0.6B-Q8_0.gguf
# Relaxed verification (plan 3.3, opt-in): pure judge checks, then the real-model measurement; exact must equal plain greedy.
g++ -std=c++17 -Wall -Wextra -Werror -I native native/spec-judge-tests.cpp -o "$out/bin/spec-judge"
"$out/bin/spec-judge"
g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/relaxed-verify-llama-tests.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/speculative-draft.cpp native/grammar-drafter.cpp native/grammar-after-sampling.cpp native/grammar-vocab.cpp native/ngram-draft.cpp native/suffix-index.cpp \
  native/draft-selector.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp \
  native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base \
  -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/relaxed-verify-llama"
"$out/bin/relaxed-verify-llama" build/models/Qwen3-0.6B-Q8_0.gguf
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/mtp-draft-llama-tests.cpp native/mtp-draft.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/speculative-draft.cpp native/grammar-drafter.cpp native/grammar-after-sampling.cpp native/grammar-vocab.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp \
  native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp \
  native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp -L "$out/llama-host/bin" -lllama -lggml \
  -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/mtp-draft-llama"
# Qwen3.5 with its MTP block (NextN drafts); the binary prints a skip line when the GGUF is absent or has no MTP block.
"$out/bin/mtp-draft-llama" "${MTP_GGUF:-build/models-src/qwen35-2b-mtp-q4_k_m.gguf}"
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/draft-model-llama-tests.cpp native/draft-model.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/speculative-draft.cpp native/grammar-drafter.cpp native/grammar-after-sampling.cpp native/grammar-vocab.cpp native/ngram-draft.cpp native/suffix-index.cpp native/draft-selector.cpp \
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
# Lazily zero-filled KV cache (patch zz-p2-kv-lazy): identical logits and greedy tokens, residency follows the written cells.
g++ -std=c++17 -Wall -Wextra -Werror -Wno-unused-function -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/kv-lazy-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/kv-lazy-llama"
"$out/bin/kv-lazy-llama" build/models/Qwen3-0.6B-Q8_0.gguf 4096
# Untied token_embd stays out of the resident set after load (patch zz-p2-token-embd); skips on tied models.
g++ -std=c++17 -Wall -Wextra -Werror -Wno-unused-function -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/token-embd-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/token-embd-llama"
"$out/bin/token-embd-llama" build/models/minicpm5-1b/MiniCPM5-1B-Q4_K_M.gguf
# Quality of quantized KV formats against F16 (KL and greedy agreement, opt-in formats; prints, does not gate).
g++ -std=c++17 -Wall -Wextra -Werror -Wno-unused-function -I native -I "$src/include" -I "$src/ggml/include" -I "$src/src" \
  native/kv-quality-llama-tests.cpp -L "$out/llama-host/bin" -lllama -lggml -lggml-base -Wl,-rpath,"$out/llama-host/bin" -o "$out/bin/kv-quality-llama"
"$out/bin/kv-quality-llama" build/models/Qwen3-0.6B-Q8_0.gguf 1024 32
g++ -std=c++17 -Wall -Wextra -Werror -I native native/load-mode-tests.cpp -o "$out/bin/load-mode"
"$out/bin/load-mode"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-ubatch-tests.cpp -o "$out/bin/stream-ubatch"
"$out/bin/stream-ubatch"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/storage-bench.cpp -o "$out/bin/storage-bench"
echo "streaming host tests passed"

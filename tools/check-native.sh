#!/usr/bin/env bash
# Native C/C++ host tests. Sourced by tools/check.sh (same shell, same order, same environment).
llama_include="build/llama-patched"; [ -d "$llama_include/include" ] || llama_include=".tools/llama.cpp"
mkdir -p build/native-tests && g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" \
  native/reasoning-budget-tests.cpp -o build/native-tests/reasoning-budget && build/native-tests/reasoning-budget
(cd build/native-tests && g++ -std=c++17 -Wall -Wextra -Werror -I ../../native ../../native/projector-file-tests.cpp ../../native/projector-file.cpp -o projector-file && ./projector-file)
g++ -std=c++17 -Wall -Wextra -Werror -I native native/image-parts-tests.cpp -o build/native-tests/image-parts && build/native-tests/image-parts
g++ -std=c++17 -Wall -Wextra -Werror -I native native/embedding-cache-tests.cpp -o build/native-tests/embedding-cache && build/native-tests/embedding-cache
g++ -std=c++17 -Wall -Wextra -Werror -I native native/image-prefix-tests.cpp -o build/native-tests/image-prefix && build/native-tests/image-prefix
g++ -std=c++17 -Wall -Wextra -Werror -I native native/loop-guard-tests.cpp -o build/native-tests/loop-guard && build/native-tests/loop-guard
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-cache-tests.cpp -o build/native-tests/prompt-cache && build/native-tests/prompt-cache
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-segments-tests.cpp -o build/native-tests/prompt-segments && build/native-tests/prompt-segments
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-spans-tests.cpp -o build/native-tests/prompt-spans && build/native-tests/prompt-spans
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-snapshot-tests.cpp native/prefix-snapshot-file.cpp -o build/native-tests/prefix-snapshot && build/native-tests/prefix-snapshot
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-snapshot-safety-tests.cpp native/prefix-snapshot-file.cpp -o build/native-tests/prefix-snapshot-safety && build/native-tests/prefix-snapshot-safety
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-snapshot-guard-tests.cpp native/prefix-snapshot-file.cpp -o build/native-tests/prefix-snapshot-guard && build/native-tests/prefix-snapshot-guard
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-snapshot-write-tests.cpp -o build/native-tests/prefix-snapshot-write && build/native-tests/prefix-snapshot-write
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-boundary-tests.cpp -o build/native-tests/prefix-boundary && build/native-tests/prefix-boundary
g++ -std=c++17 -Wall -Wextra -Werror -I native native/step-checkpoint-tests.cpp -o build/native-tests/step-checkpoint && build/native-tests/step-checkpoint
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefill-batches-tests.cpp -o build/native-tests/prefill-batches && build/native-tests/prefill-batches
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-reuse-tests.cpp -o build/native-tests/prefix-reuse && build/native-tests/prefix-reuse
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-progress-tests.cpp -o build/native-tests/prefix-progress && build/native-tests/prefix-progress
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/kv-cache-types-tests.cpp -o build/native-tests/kv-cache-types && build/native-tests/kv-cache-types
g++ -std=c++17 -Wall -Wextra -Werror -I native native/kv-growth-guard-tests.cpp -o build/native-tests/kv-growth-guard && build/native-tests/kv-growth-guard
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/flash-attention-policy-tests.cpp -o build/native-tests/flash-attention-policy && build/native-tests/flash-attention-policy
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/gpu-load-policy-tests.cpp -o build/native-tests/gpu-load-policy && build/native-tests/gpu-load-policy
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/output-head-policy-tests.cpp -o build/native-tests/output-head-policy && build/native-tests/output-head-policy
g++ -std=c++17 -Wall -Wextra -Werror -I native native/mtp-draft-rows-tests.cpp -o build/native-tests/mtp-draft-rows && build/native-tests/mtp-draft-rows
g++ -std=c++17 -Wall -Wextra -Werror -I native native/test-knobs-tests.cpp -o build/native-tests/test-knobs && build/native-tests/test-knobs
g++ -std=c++17 -Wall -Wextra -Werror -I native native/batch-mode-tests.cpp -o build/native-tests/batch-mode && build/native-tests/batch-mode
g++ -std=c++17 -Wall -Wextra -Werror -I native native/thermal-band-tests.cpp -o build/native-tests/thermal-band && build/native-tests/thermal-band
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/abort-signal-tests.cpp -o build/native-tests/abort-signal && build/native-tests/abort-signal
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/sampling-options-tests.cpp -o build/native-tests/sampling-options && build/native-tests/sampling-options
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/generate-request-tests.cpp -o build/native-tests/generate-request && build/native-tests/generate-request
g++ -std=c++17 -Wall -Wextra -Werror -I native native/tool-call-block-tests.cpp -o build/native-tests/tool-call-block && build/native-tests/tool-call-block
g++ -std=c++17 -Wall -Wextra -Werror -I native native/thought-grammar-tests.cpp native/thought-grammar.cpp -o build/native-tests/thought-grammar && build/native-tests/thought-grammar
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/log-tests.cpp -o build/native-tests/log-tests && build/native-tests/log-tests
g++ -std=c++17 -Wall -Wextra -Werror -I native native/streaming-layout-tests.cpp -o build/native-tests/streaming-layout && build/native-tests/streaming-layout
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/suffix-index-tests.cpp native/suffix-index.cpp -o build/native-tests/suffix-index && build/native-tests/suffix-index
g++ -std=c++17 -Wall -Wextra -Werror -I native native/speculative-limits-tests.cpp -o build/native-tests/speculative-limits && build/native-tests/speculative-limits
g++ -std=c++17 -Wall -Wextra -Werror -I native native/spec-judge-tests.cpp -o build/native-tests/spec-judge && build/native-tests/spec-judge
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/draft-selector-tests.cpp native/draft-selector.cpp native/suffix-index.cpp -o build/native-tests/draft-selector && build/native-tests/draft-selector
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/user-history-tests.cpp native/suffix-index.cpp -o build/native-tests/user-history && build/native-tests/user-history
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-plan-tests.cpp native/stream-plan.cpp -o build/native-tests/stream-plan && build/native-tests/stream-plan
g++ -std=c++17 -Wall -Wextra -Werror -I native native/placement-tests.cpp -o build/native-tests/placement && build/native-tests/placement
g++ -std=c++17 -Wall -Wextra -Werror -I native native/page-faults-tests.cpp native/page-faults.cpp -o build/native-tests/page-faults && build/native-tests/page-faults
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-marker-walk-tests.cpp -o build/native-tests/stream-marker-walk && build/native-tests/stream-marker-walk
g++ -std=c++17 -Wall -Wextra -Werror -I native native/cpu-variant-pick-tests.cpp -o build/native-tests/cpu-variant-pick && build/native-tests/cpu-variant-pick
g++ -std=c++17 -Wall -Wextra -Werror -I native native/checked-add-tests.cpp -o build/native-tests/checked-add && build/native-tests/checked-add
g++ -std=c++17 -Wall -Wextra -Werror -I native native/generation-telemetry-tests.cpp native/generation-telemetry.cpp native/page-faults.cpp -o build/native-tests/generation-telemetry && build/native-tests/generation-telemetry
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-tests.cpp native/stream-ring.cpp -o build/native-tests/stream-ring && timeout 120 build/native-tests/stream-ring
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-abort-tests.cpp native/stream-ring.cpp -o build/native-tests/stream-ring-abort && timeout 60 build/native-tests/stream-ring-abort
g++ -std=c++17 -Wall -Wextra -Werror -I native native/tuning-context-tests.cpp -o build/native-tests/tuning-context && build/native-tests/tuning-context
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-release-tests.cpp native/stream-ring.cpp -o build/native-tests/stream-ring-release && timeout 60 build/native-tests/stream-ring-release
# llm-profiler host checks: percentiles, JSON, thermal gate parsing, KGSL helpers (no llama dependency).
P=tools/llm-profiler; g++ -std=c++17 -Wall -Wextra -Werror -I "$P" "$P/selftest.cpp" "$P/thermal_gate.cpp" "$P/sources_gpu.cpp" "$P/sources.cpp" "$P/sources_hw.cpp" "$P/sysfs.cpp" -o build/native-tests/llm-profiler-selftest && build/native-tests/llm-profiler-selftest
g++ -std=c++17 -Wall -Wextra -Werror native/fp16-dot-patch-tests.cpp -o build/native-tests/fp16-dot-patch && build/native-tests/fp16-dot-patch "$llama_include/ggml/src/ggml-cpu/simd-mappings.h"
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-reader-tests.cpp native/stream-reader.cpp -o build/native-tests/stream-reader && build/native-tests/stream-reader
g++ -std=c++17 -Wall -Wextra -Werror -I native native/batch-step-tests.cpp -o build/native-tests/batch-step && build/native-tests/batch-step
g++ -std=c++17 -Wall -Wextra -Werror -I native native/batch-budget-tests.cpp -o build/native-tests/batch-budget && build/native-tests/batch-budget
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$llama_include/include" -I "$llama_include/ggml/include" \
  native/batch-group-tests.cpp native/batch-group.cpp native/batch-step-run.cpp -o build/native-tests/batch-group && timeout 60 build/native-tests/batch-group
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$llama_include/include" -I "$llama_include/ggml/include" \
  native/batch-group-prefill-tests.cpp native/batch-group.cpp native/batch-step-run.cpp -o build/native-tests/batch-group-prefill && timeout 60 build/native-tests/batch-group-prefill
bash tools/sandbox-module-checks.sh
bash tools/check-micropython.sh
python3 -I tools/module_wiring_checks.py
python3 -I tools/log_privacy_checks.py
python3 -I tools/eval/stats_util_checks.py
# Grammar-forced drafts (speculative-draft.cpp): identical greedy output on four JSON schemas. Needs a host GGUF and libllama
# from the streaming host build; without them the check says so and does not pass silently.
GRAMMAR_MODEL="${NODELLM_GRAMMAR_MODEL:-build/models/Qwen3-0.6B-Q8_0.gguf}"
if [ -f "$GRAMMAR_MODEL" ] && [ -f build/streaming-v3/llama-host/bin/libllama.so ]; then
  mkdir -p build/native-tests && bash -c '
    L=build/streaming-v3/llama-host/bin
    g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I build/llama-patched/include -I build/llama-patched/ggml/include -I build/llama-patched/src \
      native/grammar-draft-llama-tests.cpp native/speculative-decoder.cpp native/speculative-accept.cpp native/speculative-draft.cpp \
      native/grammar-drafter.cpp native/grammar-vocab.cpp native/grammar-after-sampling.cpp native/ngram-draft.cpp native/suffix-index.cpp \
      native/draft-selector.cpp native/stream-plan.cpp native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp \
      native/streaming-gguf.cpp native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp \
      -L $L -lllama -lggml -lggml-base -Wl,-rpath,$PWD/$L -o build/native-tests/grammar-draft-llama \
    && timeout 900 build/native-tests/grammar-draft-llama "$1" 2>build/native-tests/grammar-draft.err' _ "$GRAMMAR_MODEL" \
  || { echo "FAILED grammar-draft-llama (see build/native-tests/grammar-draft.err)"; exit 1; }
else
  echo "SKIP grammar-draft-llama: needs $GRAMMAR_MODEL and build/streaming-v3/llama-host/bin/libllama.so"
fi
# Continuous batching with a real GGUF: lanes decode bit-identically to a solo run (docs/continuous-batching.md). The first run
# builds a host libllama into build/batch-host (about a minute). Only the 0.6B model here; the hybrid runs in tools/batch-host-tests.sh.
if [ -f build/models/Qwen3-0.6B-Q8_0.gguf ]; then
  bash tools/llama-source.sh > /dev/null && bash tools/batch-host-tests.sh build/models/Qwen3-0.6B-Q8_0.gguf:exact > build/batch-host-last.log 2>&1 \
    || { echo "FAILED batch-host-tests (see build/batch-host-last.log)"; exit 1; }
else
  echo "SKIP batch-host-tests: needs build/models/Qwen3-0.6B-Q8_0.gguf"
fi
# Abort on a persistent ggml pool leaves no worker in the old graph (solo-chain abort race); needs the host libggml built just above.
if [ -f build/batch-host/llama-host/bin/libggml-cpu.so ]; then
  g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I build/llama-patched/ggml/include native/pool-abort-llama-tests.cpp \
    -L build/batch-host/llama-host/bin -lggml -lggml-base -lggml-cpu -Wl,-rpath,"$PWD/build/batch-host/llama-host/bin" -o build/native-tests/pool-abort \
    && timeout 120 build/native-tests/pool-abort 1000 || { echo "FAILED pool-abort"; exit 1; }
else
  echo "SKIP pool-abort: needs build/batch-host/llama-host (built by the batch-host tests)"
fi
# SQLite sandbox module host check (vendored amalgamation; flags must match native/cmake/sqlite.cmake, see native/third_party/sqlite/SOURCE.md).
gcc -std=gnu99 -O2 -Wall -Wextra -Werror -DSQLITE_OMIT_LOAD_EXTENSION -DSQLITE_DEFAULT_MEMSTATUS=1 -DSQLITE_THREADSAFE=0 -DSQLITE_OMIT_DEPRECATED \
  -DSQLITE_OMIT_SHARED_CACHE -D_POSIX_C_SOURCE=200809L -I native/third_party/sqlite -I native native/sqlite-runtime.c native/sqlite-guard.c \
  native/sqlite-print.c native/sqlite-host-*.c native/third_party/sqlite/sqlite3.c -o build/native-tests/sqlite-host && build/native-tests/sqlite-host \
  || { echo "FAILED sqlite-host"; exit 1; }
# In-place recurrent state (GGML_OP_GATED_DELTA_NET_INPLACE) against the host libggml built by the batch-host tests; the logits test also needs a hybrid GGUF.
if [ -f build/batch-host/llama-host/bin/libggml-cpu.so ]; then
  L=build/batch-host/llama-host/bin
  g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I build/llama-patched/ggml/include native/gdn-inplace-op-tests.cpp \
    -L $L -lggml -lggml-base -lggml-cpu -Wl,-rpath,"$PWD/$L" -o build/native-tests/gdn-inplace-op && timeout 300 build/native-tests/gdn-inplace-op \
    || { echo "FAILED gdn-inplace-op"; exit 1; }
  hybrid=""; for m in build/models-src/qwen35-2b-mtp-q4_k_m.gguf build/x10/draft-model/gguf/q35-08b-Q4_0.gguf; do [ -f "$m" ] && { hybrid="$m"; break; }; done
  if [ -n "$hybrid" ]; then
    g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread -I native -I build/llama-patched/include -I build/llama-patched/ggml/include \
      native/recurrent-inplace-llama-tests.cpp -L $L -lllama -lggml -lggml-base -lggml-cpu -Wl,-rpath,"$PWD/$L" -o build/native-tests/recurrent-inplace \
      && timeout 600 build/native-tests/recurrent-inplace "$hybrid" || { echo "FAILED recurrent-inplace"; exit 1; }
  else
    echo "SKIP recurrent-inplace: needs a hybrid recurrent GGUF (see tools/batch-host-tests.sh)"
  fi
else
  echo "SKIP gdn-inplace-op, recurrent-inplace: need build/batch-host/llama-host (built by the batch-host tests)"
fi

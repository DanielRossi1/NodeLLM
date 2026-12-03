#!/usr/bin/env bash
# Native C/C++ host tests. Sourced by tools/check.sh (same shell, same order, same environment).
llama_include="build/llama-patched"; [ -d "$llama_include/include" ] || llama_include=".tools/llama.cpp"
mkdir -p build/native-tests && g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" \
  native/reasoning-budget-tests.cpp -o build/native-tests/reasoning-budget && build/native-tests/reasoning-budget
g++ -std=c++17 -Wall -Wextra -Werror -I native native/loop-guard-tests.cpp -o build/native-tests/loop-guard && build/native-tests/loop-guard
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-cache-tests.cpp -o build/native-tests/prompt-cache && build/native-tests/prompt-cache
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-segments-tests.cpp -o build/native-tests/prompt-segments && build/native-tests/prompt-segments
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prompt-spans-tests.cpp -o build/native-tests/prompt-spans && build/native-tests/prompt-spans
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-snapshot-tests.cpp native/prefix-snapshot-file.cpp -o build/native-tests/prefix-snapshot && build/native-tests/prefix-snapshot
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-boundary-tests.cpp -o build/native-tests/prefix-boundary && build/native-tests/prefix-boundary
g++ -std=c++17 -Wall -Wextra -Werror -I native native/step-checkpoint-tests.cpp -o build/native-tests/step-checkpoint && build/native-tests/step-checkpoint
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefill-batches-tests.cpp -o build/native-tests/prefill-batches && build/native-tests/prefill-batches
g++ -std=c++17 -Wall -Wextra -Werror -I native native/prefix-reuse-tests.cpp -o build/native-tests/prefix-reuse && build/native-tests/prefix-reuse
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/kv-cache-types-tests.cpp -o build/native-tests/kv-cache-types && build/native-tests/kv-cache-types
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/flash-attention-policy-tests.cpp -o build/native-tests/flash-attention-policy && build/native-tests/flash-attention-policy
g++ -std=c++17 -Wall -Wextra -Werror -I native native/output-head-policy-tests.cpp -o build/native-tests/output-head-policy && build/native-tests/output-head-policy
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/sampling-options-tests.cpp -o build/native-tests/sampling-options && build/native-tests/sampling-options
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/generate-request-tests.cpp -o build/native-tests/generate-request && build/native-tests/generate-request
g++ -std=c++17 -Wall -Wextra -Werror -I native native/tool-call-block-tests.cpp -o build/native-tests/tool-call-block && build/native-tests/tool-call-block
g++ -std=c++17 -Wall -Wextra -Werror -I native native/thought-grammar-tests.cpp native/thought-grammar.cpp -o build/native-tests/thought-grammar && build/native-tests/thought-grammar
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/ggml/include" native/log-tests.cpp -o build/native-tests/log-tests && build/native-tests/log-tests
g++ -std=c++17 -Wall -Wextra -Werror -I native native/streaming-layout-tests.cpp -o build/native-tests/streaming-layout && build/native-tests/streaming-layout
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/suffix-index-tests.cpp native/suffix-index.cpp -o build/native-tests/suffix-index && build/native-tests/suffix-index
g++ -std=c++17 -Wall -Wextra -Werror -I native -I "$llama_include/include" -I "$llama_include/ggml/include" native/user-history-tests.cpp native/suffix-index.cpp -o build/native-tests/user-history && build/native-tests/user-history
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-plan-tests.cpp native/stream-plan.cpp -o build/native-tests/stream-plan && build/native-tests/stream-plan
g++ -std=c++17 -Wall -Wextra -Werror -I native native/page-faults-tests.cpp native/page-faults.cpp -o build/native-tests/page-faults && build/native-tests/page-faults
g++ -std=c++17 -Wall -Wextra -Werror -I native native/generation-telemetry-tests.cpp native/generation-telemetry.cpp native/page-faults.cpp -o build/native-tests/generation-telemetry && build/native-tests/generation-telemetry
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-tests.cpp native/stream-ring.cpp -o build/native-tests/stream-ring && timeout 120 build/native-tests/stream-ring
g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-reader-tests.cpp native/stream-reader.cpp -o build/native-tests/stream-reader && build/native-tests/stream-reader
g++ -std=c++17 -Wall -Wextra -Werror -I native native/batch-step-tests.cpp -o build/native-tests/batch-step && build/native-tests/batch-step
g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native -I "$llama_include/include" -I "$llama_include/ggml/include" \
  native/batch-group-tests.cpp native/batch-group.cpp -o build/native-tests/batch-group && timeout 60 build/native-tests/batch-group
bash tools/sandbox-module-checks.sh
bash tools/check-micropython.sh
python3 -I tools/module_wiring_checks.py

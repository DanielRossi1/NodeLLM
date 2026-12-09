// Host check: the GPU path is refused for streaming and quantized KV, and never speculates.
#include "gpu-load-policy.hpp"
#include <cassert>
#include <cstdio>

int main() {
    assert(gpu_load_refusal(false, GGML_TYPE_F16, true) == nullptr);
    assert(gpu_load_refusal(true, GGML_TYPE_F16, true) != nullptr);
    assert(gpu_load_refusal(false, GGML_TYPE_Q8_0, true) != nullptr);
    assert(gpu_load_refusal(false, GGML_TYPE_F16, false) != nullptr);
    assert(speculation_allowed(false, false, false));
    assert(!speculation_allowed(true, false, false) && !speculation_allowed(false, true, false) && !speculation_allowed(false, false, true));
    assert(recurrent_snapshots(false, 16) == 16 && recurrent_snapshots(true, 16) == 0);
    std::puts("GPU load policy checks passed");
    return 0;
}

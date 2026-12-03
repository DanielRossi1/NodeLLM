// Host check: the two-pass output layer is requested for resident loads and never for streamed weights.
#include "output-head-policy.hpp"
#include <cassert>
#include <cstdio>
#include <cstring>

int main() {
    assert(output_head_coarse_type(true) == nullptr);
    assert(std::strcmp(output_head_coarse_type(false), "q2_K") == 0);
    apply_output_head_policy(false);
    assert(std::getenv("LLAMA_TWO_PASS_HEAD") && std::strcmp(std::getenv("LLAMA_TWO_PASS_HEAD"), "q2_K") == 0);
    assert(std::getenv("LLAMA_TWO_PASS_MAX_ROWS") && std::strcmp(std::getenv("LLAMA_TWO_PASS_MAX_ROWS"), "64") == 0);
    apply_output_head_policy(true);
    assert(std::getenv("LLAMA_TWO_PASS_MAX_ROWS") == nullptr);
    assert(std::getenv("LLAMA_TWO_PASS_HEAD") == nullptr);
    std::puts("Output head policy checks passed");
    return 0;
}

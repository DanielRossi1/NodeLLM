// Host check: the two-pass output layer is requested for resident loads and never for streamed weights, and the
// choice travels in the options struct without touching the process environment.
#include "output-head-policy.hpp"
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>

int main() {
    assert(output_head_coarse_type(true) == nullptr);
    assert(std::strcmp(output_head_coarse_type(false), "q2_K") == 0);
    unsetenv("LLAMA_TWO_PASS_HEAD");
    unsetenv("LLAMA_TWO_PASS_MAX_ROWS");
    const nodellm_options resident = output_head_options(false);
    assert(std::strcmp(resident.two_pass_head, "q2_K") == 0 && resident.two_pass_max_rows == 64);
    assert(resident.two_pass_candidates < 0 && resident.cpu_pin == nullptr && resident.solo_max < 0); // untouched = env/default
    const nodellm_options exact = output_head_options(true);
    assert(std::strcmp(exact.two_pass_head, "0") == 0 && exact.two_pass_max_rows < 0);
    assert(std::getenv("LLAMA_TWO_PASS_HEAD") == nullptr && std::getenv("LLAMA_TWO_PASS_MAX_ROWS") == nullptr);
    assert(resident.mtp_draft_rows == -1 && exact.mtp_draft_rows == -1);  // default: the model decides (16384 with an MTP block)
    assert(output_head_options(false, 0).mtp_draft_rows == 0 && output_head_options(true, 16384).mtp_draft_rows == 16384);
    std::puts("Output head policy checks passed");
    return 0;
}

// Host test of the batch mode policy: parsing and the row limits. The kernels themselves are checked on the phone
// (build/x10/p-kernels: ops-invariance, logits-invariance-llama in both modes).
#include "batch-mode.hpp"
#include <cassert>

int main() {
    assert(parse_batch_mode(nullptr) == BatchMode::Invariant);
    assert(parse_batch_mode("") == BatchMode::Invariant);
    assert(parse_batch_mode("invariant") == BatchMode::Invariant);
    assert(parse_batch_mode("FAST") == BatchMode::Invariant);  // exact by default: only the exact word enables FAST
    assert(parse_batch_mode("fast") == BatchMode::Fast);
    assert(batch_mode_rows(BatchMode::Invariant) == 64);
    assert(batch_mode_rows(BatchMode::Fast) == 0);
    return 0;
}

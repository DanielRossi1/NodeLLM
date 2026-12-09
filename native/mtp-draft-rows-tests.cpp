// Host check: the MTP draft head width (mtp-draft-rows.hpp). Truncated heads scan only their first rows, a missing or
// out-of-range value means the full vocabulary, and the step cost grows with the rows read. Drafts are verified by the
// target, so this width never changes the output; the identity check needs an MTP GGUF (streaming-host-tests.sh).
#include "mtp-draft-rows.hpp"
#include <cassert>
#include <cmath>
#include <cstdio>

int main() {
    constexpr int32_t kVocab = 248320;  // Qwen3.5 tied output matrix (token rows)
    const MtpDraftWidth full = mtp_draft_width(0, kVocab);
    assert(full.rows == kVocab && std::fabs(full.step_cost - 0.325f) < 0.01f);
    assert(mtp_draft_width(kVocab, kVocab).rows == kVocab);         // exactly the vocabulary: not truncated
    assert(mtp_draft_width(kVocab + 5, kVocab).rows == kVocab);     // above the vocabulary: full head
    assert(mtp_draft_width(-3, kVocab).rows == kVocab);             // negative (unset): full head
    const MtpDraftWidth k16 = mtp_draft_width(16384, kVocab);
    const MtpDraftWidth k32 = mtp_draft_width(32768, kVocab);
    assert(k16.rows == 16384 && k32.rows == 32768);
    assert(std::fabs(k16.step_cost - 0.072f) < 0.004f);             // bench: 8.2 ms / 113.6 ms
    assert(std::fabs(k32.step_cost - 0.087f) < 0.006f);             // bench: 9.9 ms / 113.6 ms
    assert(k16.step_cost < k32.step_cost && k32.step_cost < full.step_cost);
    assert(mtp_draft_width(1, 1).rows == 1 && mtp_draft_width(0, 0).rows == 0);  // degenerate vocabularies stay defined
    std::puts("MTP draft width checks passed");
    return 0;
}

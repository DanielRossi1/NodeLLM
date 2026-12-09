// Model-free tests of the speculative step limits (speculative-limits.hpp).
#include "speculative-limits.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }

int main() {
    expect(context_free(4096, 4096, 100) == 3996, "free positions of the context");
    expect(context_free(4096, 1024, 100) == 924, "the per-sequence window bounds the context when smaller");
    expect(context_free(4096, 0, 100) == 3996, "a zero window is ignored");
    expect(context_free(4096, 4096, 4096) == 0 && context_free(4096, 4096, 5000) == 0, "a full or overrun context has no room");
    expect(context_free(INT64_MAX, INT64_MAX, 0) == INT32_MAX, "huge contexts saturate instead of overflowing");

    expect(draft_cap(3, 100, 1000, 512, 512) == 3, "the configured maximum rules when nothing else binds");
    expect(draft_cap(8, 3, 1000, 512, 512) == 2, "remaining 3: first token plus 2 drafts at most");
    expect(draft_cap(8, 2, 1000, 512, 512) == 1 && draft_cap(8, 1, 1000, 512, 512) == 0, "remaining 1 allows no draft");
    expect(draft_cap(8, 100, 3, 512, 512) == 2 && draft_cap(8, 100, 1, 512, 512) == 0, "context room bounds the batch");
    expect(draft_cap(8, 100, 1000, 4, 512) == 3 && draft_cap(8, 100, 1000, 512, 2) == 1, "n_batch and n_ubatch bound the batch");
    expect(draft_cap(64, 1000, 1000, 4096, 4096) == BatchCostModel::kMaxRows - 2, "the cost model row table bounds the batch");
    expect(draft_cap(3, 0, 1000, 512, 512) == 0 && draft_cap(3, -5, 0, 0, 0) == 0, "never negative");

    expect(bonus_wanted(10, 3) && bonus_wanted(5, 3), "a bonus is drawn when more tokens are wanted");
    expect(!bonus_wanted(4, 3) && !bonus_wanted(1, 0), "no bonus when first plus drafts already cover the request");
    std::puts("speculative limits checks passed");
}

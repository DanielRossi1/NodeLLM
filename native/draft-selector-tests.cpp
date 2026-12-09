// Model-free tests of DraftSelector bookkeeping: provisional token promotion, cap and reserve (no MTP source).
#include "draft-selector.hpp"
#include <cstdio>
#include <cstdlib>

namespace {
using Tokens = std::vector<llama_token>;
void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }

Tokens repeating(int n) {  // 1..9 repeated: a long period makes every continuation predictable
    Tokens t;
    for (int i = 0; i < n; ++i) t.push_back(1 + i % 9);
    return t;
}

// Grows the context one token at a time exactly like the decoder (first is decoded next) and records every draft.
std::vector<Tokens> run(SuffixIndex *history, size_t reserve, int cap) {
    DraftSelectorConfig config;
    config.reserve_tokens = reserve;
    DraftSelector selector(history, nullptr, config);
    const Tokens text = repeating(60);
    Tokens fed(text.begin(), text.begin() + 20);
    std::vector<Tokens> drafts;
    for (size_t i = 20; i < text.size(); ++i) {
        drafts.push_back(selector.propose(fed, text[i], cap));
        fed.push_back(text[i]);
    }
    return drafts;
}

void promotion_equals_rebuild() {
    // Reference: a new selector per step sees the same fed/first and no provisional state.
    const Tokens text = repeating(60);
    DraftSelectorConfig config;
    DraftSelector live(nullptr, nullptr, config);
    Tokens fed(text.begin(), text.begin() + 20);
    for (size_t i = 20; i < text.size(); ++i) {
        DraftSelector fresh(nullptr, nullptr, config);
        expect(live.propose(fed, text[i]) == fresh.propose(fed, text[i]), "promoted provisional token gives the same draft as a rebuild");
        fed.push_back(text[i]);
    }
}

void diverged_context_is_rebuilt() {
    DraftSelectorConfig config;
    DraftSelector selector(nullptr, nullptr, config);
    Tokens fed = repeating(30);
    selector.propose(fed, 4);  // provisional 4 ...
    fed.push_back(7);          // ... but the context continued with 7 (a rejected-then-corrected token)
    fed.push_back(8);
    DraftSelector fresh(nullptr, nullptr, config);
    expect(selector.propose(fed, 9) == fresh.propose(fed, 9), "a different decoded token replaces the provisional one");
    Tokens shorter(fed.begin(), fed.begin() + 10);
    DraftSelector other(nullptr, nullptr, config);
    expect(selector.propose(shorter, 1) == other.propose(shorter, 1), "a shorter context rebuilds the index");
}

void cap_limits_the_draft() {
    DraftSelectorConfig config;
    config.max_draft = 6;
    const Tokens text = repeating(60);
    Tokens fed(text.begin(), text.begin() + 40);
    size_t longest = 0;
    for (int cap : {0, 1, 2, 100}) {
        DraftSelector selector(nullptr, nullptr, config);
        const Tokens draft = selector.propose(fed, text[40], cap);
        expect(draft.size() <= static_cast<size_t>(cap), "the draft never exceeds the cap");
        longest = std::max(longest, draft.size());
    }
    expect(longest >= 1, "a repetitive context still drafts under a larger cap");
}

void reserve_keeps_the_anchor() {
    SuffixIndex history(64);  // limit 80 positions
    for (int i = 0; i < 70; ++i) history.append(100 + i % 7);
    const auto with_reserve = run(&history, 60 + 2, 3);
    expect(history.size() > 0 && !with_reserve.empty(), "history survives a context larger than the free room");
    SuffixIndex big(64);
    for (int i = 0; i < 70; ++i) big.append(100 + i % 7);
    big.reserve(30);
    expect(big.size() + 30 < 80, "reserve compacts the oldest history to leave room");
    const size_t before = big.size();
    for (int i = 0; i < 30; ++i) big.append(i);
    expect(big.size() == before + 30, "no compaction during the reserved appends");
}
}  // namespace

int main() {
    promotion_equals_rebuild();
    diverged_context_is_rebuilt();
    cap_limits_the_draft();
    reserve_keeps_the_anchor();
    std::puts("draft selector checks passed");
}

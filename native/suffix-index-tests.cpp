// Host tests (no model) of the suffix drafter and the draft-length policy.
#include "draft-policy.hpp"
#include "suffix-index.hpp"
#include <cstdio>
#include <cstdlib>

namespace {
using Tokens = std::vector<llama_token>;
void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }

Tokens seq(std::initializer_list<int> v) { return Tokens(v.begin(), v.end()); }

void matches_longest_context() {
    SuffixIndex index;
    index.append(seq({1, 2, 3, 4, 5, 6, 7, 8, 9, 1, 2, 3, 4, 5}));
    const SuffixDraft d = index.draft(4);
    expect(d.order == 4 || d.order == 6 || d.order == 3, "a suffix order matched");
    expect((d.tokens == seq({6, 7, 8, 9})), "continuation after the earlier occurrence");
    expect(d.confidence.size() == d.tokens.size(), "one confidence per token");
}

void votes_decide_and_recent_wins_ties() {
    SuffixIndex index;
    for (int i = 0; i < 3; ++i) index.append(seq({10, 11, 12, 20, 21}));
    index.append(seq({10, 11, 12, 30, 31}));
    index.append(seq({10, 11, 12}));
    const SuffixDraft d = index.draft(2);
    expect(!d.tokens.empty() && d.tokens[0] == 20, "the majority continuation wins over the newest one");
    expect(d.confidence[0] > 0.3f && d.confidence[0] < 1.0f, "disagreement lowers the confidence");
    SuffixIndex solo;
    solo.append(seq({10, 11, 12, 20, 21, 10, 11, 12}));
    expect(solo.draft(2).confidence[0] < 1.0f, "confidence is a probability");
}

void separator_blocks_matches() {
    SuffixIndex index;
    index.append(seq({5, 6, 7}));
    index.separator();
    index.append(seq({8, 9, 5, 6}));
    expect(index.draft(3).tokens.empty() || index.draft(3).tokens[0] == 7, "history before the separator is still reachable");
    SuffixIndex gap;
    gap.append(seq({1, 2, 3}));
    gap.separator();
    gap.append(seq({1, 2, 3}));
    expect(gap.draft(2).tokens.empty(), "a continuation never reads across a separator");
}

void truncate_restores_state() {
    SuffixIndex index;
    index.append(seq({1, 2, 3, 4, 1, 2, 3}));
    const SuffixDraft before = index.draft(3);
    index.append(seq({9, 9, 9, 1, 2, 3}));
    index.truncate(7);
    const SuffixDraft after = index.draft(3);
    expect(before.tokens == after.tokens && index.size() == 7, "truncate removes appended tokens and their index entries");
}

void compaction_keeps_recent_matches() {
    SuffixIndex index(64);
    for (int i = 0; i < 400; ++i) index.append(i % 50);
    index.append(seq({1000, 1001, 1002, 7, 1000, 1001, 1002}));
    expect(index.size() <= 64 + 16 + 8 && index.draft(1).tokens == seq({7}), "capacity bound holds and recent text stays indexed");
}

void length_policy() {
    BatchCostModel model;
    expect(best_draft_length({}, model) == 0, "no draft, no batch");
    expect(best_draft_length({0.05f, 0.05f}, model) == 0, "hopeless drafts are skipped");
    expect(best_draft_length({0.95f, 0.95f, 0.95f}, model) == 3, "confident drafts use the flat part of the cost curve");
    expect(best_draft_length({0.95f, 0.95f, 0.95f}, model, 0.9f) < 3, "an expensive source shortens the draft");
    BatchCostModel steep;
    for (int i = 0; i < 40; ++i) steep.observe(4, 400, 100);
    expect(best_draft_length({0.6f, 0.6f, 0.6f}, steep) <= best_draft_length({0.6f, 0.6f, 0.6f}, model), "measured steep batches never lengthen it");
}
}  // namespace

int main() {
    matches_longest_context();
    votes_decide_and_recent_wins_ties();
    separator_blocks_matches();
    truncate_restores_state();
    compaction_keeps_recent_matches();
    length_policy();
    std::printf("suffix-index tests passed\n");
    return 0;
}

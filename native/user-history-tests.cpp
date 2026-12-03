// Host tests: drafting corpora are isolated per owner, bounded in users and tokens, and clearable.
#include "user-history.hpp"
#include <cstdio>
#include <cstdlib>

namespace {
void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }
using Tokens = std::vector<llama_token>;

void owners_never_share_a_corpus() {
    UserHistories histories;
    auto *alice = histories.of("alice"), *bob = histories.of("bob");
    expect(alice && bob && alice != bob, "one index per owner");
    expect(histories.of("alice") == alice, "the same owner gets the same index");
    alice->append(Tokens{1, 2, 3, 4, 5, 6, 7, 8, 1, 2, 3});
    expect(!alice->draft(3).tokens.empty(), "the owner's own history drafts");
    bob->append(Tokens{1, 2, 3});
    expect(bob->draft(3).tokens.empty(), "another owner's history is invisible (no timing side channel)");
    expect(histories.of("") == nullptr, "anonymous requests keep no history");
}

void users_and_tokens_are_bounded() {
    UserHistories histories(2, 64);
    auto *first = histories.of("a");
    histories.of("b");
    histories.of("a");  // a is now the most recent
    histories.of("c");  // evicts b
    expect(histories.users() == 2, "at most max_users corpora");
    expect(histories.of("a") == first, "the recently used owner survives eviction");
    auto *c = histories.of("c");
    for (int i = 0; i < 1000; ++i) c->append(static_cast<llama_token>(i % 50));
    expect(c->size() <= 80, "tokens per owner stay within capacity plus the compaction slack (1.25x)");
}

void long_contexts_use_a_private_index() {
    UserHistories histories(2, 64);
    expect(histories.of("a", 32) != nullptr, "context within half the capacity uses the corpus");
    expect(histories.of("a", 33) == nullptr, "a longer context gets a private index");
}

void clear_drops_everything() {
    UserHistories histories;
    histories.of("a")->append(Tokens{1, 2, 3});
    histories.clear();
    expect(histories.users() == 0, "clear removes every corpus");
    expect(histories.of("a")->size() == 0, "a cleared owner starts empty");
}
}  // namespace

int main() {
    owners_never_share_a_corpus();
    users_and_tokens_are_bounded();
    long_contexts_use_a_private_index();
    clear_drops_everything();
    std::puts("user-history tests passed");
}

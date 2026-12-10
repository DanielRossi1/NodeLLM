#include "prompt-cache.hpp"
#include <cassert>
#include <cstdio>

int main() {
    PromptCache<int> cache;
    assert(cache.reusable("alice", {1, 2, 3}) == 0); // empty cache
    cache.owner = "alice"; cache.tokens = {1, 2, 3, 4, 5};
    assert(cache.reusable("alice", {1, 2, 3, 4, 5, 6, 7}) == 5);   // next tool step: only new tokens are decoded
    assert(cache.reusable("alice", {1, 2, 3, 4, 5}) == 4);         // identical prompt: last token decoded for logits
    assert(cache.reusable("alice", {1, 2, 9, 4}) == 2);            // diverging history (edit, other chat)
    assert(cache.reusable("bob", {1, 2, 3, 4, 5, 6}) == 0);        // another user never reuses alice's cache
    assert(cache.reusable("", {1, 2, 3, 4, 5, 6}) == 0);           // no owner: probes and counts always start clean
    assert(cache.reusable("alice", {}) == 0 && cache.reusable("alice", {1}) == 0);
    assert(PromptCache<int>::window_covers(5000, 0, 3000));         // full attention
    assert(PromptCache<int>::window_covers(5000, 1024, 3976));     // window still cached
    assert(!PromptCache<int>::window_covers(5000, 1024, 4100));    // evicted cells: decode again from the start
    cache.chunk_ends = {3, 5}; cache.media.push_back(MediaSpan{1, 2, 1, "x"});
    assert(cache.reusable("alice", {1, 2, 3, 4, 5, 6, 7}) == 0);   // cells of an image turn: a text request starts clean
    cache.clear(); assert(cache.owner.empty() && cache.tokens.empty() && cache.media.empty() && cache.chunk_ends.empty());
    std::puts("Prompt cache checks passed: same-owner prefix, last token re-decoded, divergence, other owners, empty owner, sliding window");
}

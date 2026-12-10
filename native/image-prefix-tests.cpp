#include "image-prefix.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); std::exit(1); } }

/** Chunks: text(head), image(6 cells, 3 positions), text(tail). */
static CellPrompt prompt(const std::string &id, std::vector<CellToken> head, std::vector<CellToken> tail, size_t cells = 6, int positions = 3) {
    CellPrompt result;
    result.tokens = head;
    result.ends.push_back(head.size());
    result.media.push_back(MediaSpan{head.size(), cells, positions, id});
    result.tokens.insert(result.tokens.end(), cells, kMediaCell);
    result.ends.push_back(result.tokens.size());
    result.tokens.insert(result.tokens.end(), tail.begin(), tail.end());
    result.ends.push_back(result.tokens.size());
    return result;
}

static PromptCache<CellToken> kept(const CellPrompt &prompt, const std::string &owner, std::vector<CellToken> generated) {
    PromptCache<CellToken> cache; cache.owner = owner; cache.tokens = prompt.tokens; cache.media = prompt.media; cache.chunk_ends = prompt.ends;
    cache.tokens.insert(cache.tokens.end(), generated.begin(), generated.end());
    return cache;
}

int main() {
    const auto first = prompt("img-a", {1, 2, 3}, {10, 11, 12, 13});
    const auto cache = kept(first, "alice", {20, 21});
    const auto longer = prompt("img-a", {1, 2, 3}, {10, 11, 12, 13, 20, 99});
    auto reuse = reusable_image_prefix(cache, "alice", longer);
    expect(reuse.cells == 9 && reuse.position == 6, "head and image are kept; the tail chunk changed so it is decoded again; position counts n_pos");
    expect(reusable_image_prefix(cache, "bob", longer).cells == 0 && reusable_image_prefix(cache, "", longer).cells == 0, "only the same owner reuses");
    expect(reusable_image_prefix(cache, "alice", prompt("img-b", {1, 2, 3}, {10, 11})).cells == 3, "another image keeps only the text before it");
    expect(reusable_image_prefix(cache, "alice", prompt("img-a", {1, 2, 3}, {10}, 5, 3)).cells == 3, "same hash with another token count is another image");
    expect(reusable_image_prefix(cache, "alice", prompt("img-a", {1, 2, 3}, {10}, 6, 2)).cells == 3, "another position advance is another image");
    expect(reusable_image_prefix(cache, "alice", prompt("img-a", {1, 2, 4}, {10, 11})).cells == 0, "a changed token inside the first chunk keeps nothing of it");
    expect(reusable_image_prefix(cache, "alice", prompt("img-a", {1, 2, 3, 4}, {10, 11})).cells == 0, "a longer first chunk is another chunk");
    expect(reusable_image_prefix(cache, "alice", prompt("img-a", {1, 2}, {10, 11})).cells == 0, "the image at another cell is not reused");
    expect(reusable_image_prefix(cache, "alice", first).cells == 9, "the last chunk is always decoded again");
    auto anonymous = first; anonymous.media[0].id.clear();
    expect(reusable_image_prefix(kept(anonymous, "alice", {}), "alice", prompt("", {1, 2, 3}, {10, 11})).cells == 3, "an image without identity is never reused");
    auto cut = kept(first, "alice", {});
    cut.tokens.resize(7);
    expect(reusable_image_prefix(cut, "alice", longer).cells == 3, "a cache that ends inside an image keeps only the text before it");
    PromptCache<CellToken> text; text.owner = "alice"; text.tokens = {1, 2, 3, 4};
    CellPrompt plain; plain.tokens = {1, 2, 3, 9, 9}; plain.ends = {2, 5};
    expect(reusable_image_prefix(text, "alice", plain).cells == 0, "cells written by a text request are never reused here (other batch split)");
    // Partial reuse inside the post-image text chunk: whole blocks only, never cells the previous answer wrote, never the last token.
    std::vector<CellToken> tail(10); for (int i = 0; i < 10; ++i) tail[i] = 10 + i;
    const auto base = prompt("img-a", {1, 2, 3}, tail);
    auto next_tail = tail; next_tail.insert(next_tail.end(), {50, 51, 52, 53}); next_tail[9] = tail[9];
    const auto next = prompt("img-a", {1, 2, 3}, next_tail);
    const auto warm = kept(base, "alice", {50, 51, 52, 53});
    auto part = reusable_image_prefix(warm, "alice", next, 4);
    expect(part.cells == 9 + 8 && part.position == 3 + 3 + 8, "two whole blocks of the tail, position counts the image n_pos");
    expect(reusable_image_prefix(warm, "alice", next, 0).cells == 9, "block 0 keeps whole chunks only");
    expect(reusable_image_prefix(warm, "alice", next, 16).cells == 9, "less than one block reuses nothing of the chunk");
    expect(reusable_image_prefix(warm, "alice", base, 4).cells == 9 + 8, "same prompt: the last token stays out");
    auto diverge = next_tail; diverge[5] = 99;
    expect(reusable_image_prefix(warm, "alice", prompt("img-a", {1, 2, 3}, diverge), 4).cells == 9 + 4, "reuse stops at the block before the change");
    auto answered = tail; answered.insert(answered.end(), {50, 51}); answered.push_back(7);
    expect(reusable_image_prefix(warm, "alice", prompt("img-a", {1, 2, 3}, answered), 4).cells == 9 + 8, "cells the answer wrote (beyond the previous prompt) are not reused");
    auto copy = cache; copy.clear();
    expect(copy.media.empty() && copy.chunk_ends.empty() && copy.tokens.empty() && copy.owner.empty(), "clear forgets the images and chunks too");
    std::puts("image-prefix tests passed");
}

#pragma once
#include <algorithm>
#include <string>
#include <vector>

/** One image in the KV cache: [cells] consecutive cells from [begin] holding the image [id]; its next position advances by [positions]. */
struct MediaSpan {
    size_t begin = 0, cells = 0;
    int positions = 0;
    std::string id;
    bool same_media(const MediaSpan &other) const { return cells == other.cells && positions == other.positions && id == other.id; }
};

/**
 * KV cache kept between requests of the same owner (one user), so a tool-loop step decodes only the tokens after the
 * previous step's prompt and answer instead of the whole conversation again. Any other owner, a cancelled or failed
 * request clears it. [tokens] mirrors exactly what is decoded in the KV cache, in position order.
 */
template <typename Token>
struct PromptCache {
    std::string owner;
    std::vector<Token> tokens;
    /** Image chunks inside [tokens] (their cells hold a placeholder token); empty for every text-only request. See image-prefix.hpp. */
    std::vector<MediaSpan> media;
    /** End cell of each chunk of the prompt that an image turn decoded (mtmd chunk by mtmd chunk); empty when the cells came from a text request. */
    std::vector<size_t> chunk_ends;
    void forget_media() { media.clear(); chunk_ends.clear(); }
    void clear() { owner.clear(); tokens.clear(); forget_media(); }
    /** Leading tokens of [prompt] already in the cache for [requester]; the last prompt token is always decoded again. */
    size_t reusable(const std::string &requester, const std::vector<Token> &prompt) const {
        if (requester.empty() || requester != owner || prompt.empty() || !chunk_ends.empty()) return 0;  // image-turn cells belong to image turns only
        const auto limit = std::min(tokens.size(), prompt.size() - 1);
        return static_cast<size_t>(std::mismatch(tokens.begin(), tokens.begin() + limit, prompt.begin()).first - tokens.begin());
    }
    /** With sliding-window attention only recent cells stay: a prefix is usable only if its last window is still cached. */
    static bool window_covers(size_t prefix, int window, int lowest_cached) {
        return window <= 0 || lowest_cached <= std::max(0, static_cast<int>(prefix) - window);
    }
};

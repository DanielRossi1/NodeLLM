#pragma once
#include <algorithm>
#include <string>
#include <vector>

/**
 * KV cache kept between requests of the same owner (one user), so a tool-loop step decodes only the tokens after the
 * previous step's prompt and answer instead of the whole conversation again. Any other owner, a cancelled or failed
 * request clears it. [tokens] mirrors exactly what is decoded in the KV cache, in position order.
 */
template <typename Token>
struct PromptCache {
    std::string owner;
    std::vector<Token> tokens;
    void clear() { owner.clear(); tokens.clear(); }
    /** Leading tokens of [prompt] already in the cache for [requester]; the last prompt token is always decoded again. */
    size_t reusable(const std::string &requester, const std::vector<Token> &prompt) const {
        if (requester.empty() || requester != owner || prompt.empty()) return 0;
        const auto limit = std::min(tokens.size(), prompt.size() - 1);
        return static_cast<size_t>(std::mismatch(tokens.begin(), tokens.begin() + limit, prompt.begin()).first - tokens.begin());
    }
    /** With sliding-window attention only recent cells stay: a prefix is usable only if its last window is still cached. */
    static bool window_covers(size_t prefix, int window, int lowest_cached) {
        return window <= 0 || lowest_cached <= std::max(0, static_cast<int>(prefix) - window);
    }
};

#include "ngram-draft.hpp"
#include <algorithm>

std::vector<llama_token> ngram_draft(const std::vector<llama_token> &history, const NgramDraftConfig &config) {
    const long size = static_cast<long>(history.size());
    for (int n = config.ngram_max; n >= config.ngram_min; --n) {
        if (size <= n) continue;
        const auto suffix = history.end() - n;
        // Most recent earlier occurrence first: recent context predicts the continuation best.
        for (long start = size - n - 1; start >= 0; --start) {
            if (!std::equal(suffix, history.end(), history.begin() + start)) continue;
            const long from = start + n;
            const long count = std::min<long>(config.max_draft, size - from);
            if (count <= 0) continue;
            return {history.begin() + from, history.begin() + from + count};
        }
    }
    return {};
}

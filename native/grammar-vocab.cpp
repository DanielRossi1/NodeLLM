#include "grammar-vocab.hpp"
#include <algorithm>
#include <memory>
#include <mutex>

namespace {
constexpr size_t kMaxPrefix = 24;

uint64_t text_hash(const char *text, size_t length) {  // FNV-1a, 64 bit
    uint64_t hash = 1469598103934665603ull;
    for (size_t i = 0; i < length; ++i) hash = (hash ^ static_cast<unsigned char>(text[i])) * 1099511628211ull;
    return hash;
}

GrammarVocab build(const llama_vocab *vocab) {
    GrammarVocab table;
    const int32_t count = llama_vocab_n_tokens(vocab);
    char buffer[256];
    for (llama_token id = 0; id < count; ++id) {
        if (llama_vocab_is_control(vocab, id) || llama_vocab_is_eog(vocab, id)) continue;
        const int32_t length = llama_token_to_piece(vocab, id, buffer, sizeof buffer, 0, false);
        if (length <= 0) continue;  // empty or too long to matter for prefixes of at most kMaxPrefix bytes
        const auto byte = static_cast<unsigned char>(buffer[0]);
        if (length == 1 && byte >= 0x20 && byte < 0x7f) table.single.emplace_back(buffer[0], id);
        table.by_text.emplace_back(text_hash(buffer, static_cast<size_t>(length)), id);
    }
    std::sort(table.by_text.begin(), table.by_text.end());
    return table;
}
}  // namespace

llama_token GrammarVocab::longest_prefix(const std::string &text) const {
    for (size_t length = std::min(text.size(), kMaxPrefix); length >= 1; --length) {
        const uint64_t hash = text_hash(text.data(), length);
        const auto it = std::lower_bound(by_text.begin(), by_text.end(), std::make_pair(hash, llama_token{-1}));
        if (it != by_text.end() && it->first == hash) return it->second;
    }
    return -1;
}

const GrammarVocab &grammar_vocab(const llama_vocab *vocab) {
    static std::mutex lock;
    static const llama_vocab *cached_for = nullptr;
    static std::unique_ptr<GrammarVocab> cached;
    std::lock_guard<std::mutex> guard(lock);
    if (cached_for != vocab || !cached) {
        cached = std::make_unique<GrammarVocab>(build(vocab));
        cached_for = vocab;
    }
    return *cached;
}

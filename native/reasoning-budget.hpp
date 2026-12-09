#pragma once
#include <llama.h>
#include <climits>
#include <string>
#include <vector>

// Closes a "<think>" block after a token budget: the closing marker is tokenized with the model's own
// tokenizer (special tokens parsed), decoded into the KV cache and accepted by the sampler, so the
// answer is generated from a consistent state. Models that never open a reasoning block are untouched.
class ReasoningBudget {
public:
    ReasoningBudget(const std::string &prompt, int budget) : budget_(budget) {
        const auto end = prompt.find_last_not_of(" \t\r\n");
        open_ = end != std::string::npos && end >= 6 && prompt.compare(end - 6, 7, "<think>") == 0;
    }
    // Feeds one generated piece; returns true when the budget is spent inside an open reasoning block.
    bool observe(const char *data, size_t size) {
        tail_.append(data, size);
        if (!seen_ && !open_) {
            const auto start = tail_.find_first_not_of(" \t\r\n");
            if (start != std::string::npos && tail_.size() - start >= 7) { seen_ = true; open_ = tail_.compare(start, 7, "<think>") == 0; }
        }
        if (open_ && tail_.find("</think>") != std::string::npos) { open_ = false; closed_ = true; }
        if (tail_.size() > 64) tail_.erase(0, tail_.size() - 16);
        if (open_) ++used_;
        return open_ && !closed_ && budget_ > 0 && used_ >= budget_;
    }
    static constexpr const char *closing = "\n</think>\n\n";
    std::vector<llama_token> closing_tokens(const llama_vocab *vocab) const {
        const std::string text(closing);
        std::vector<llama_token> tokens(text.size() + 4);
        const int count = llama_tokenize(vocab, text.data(), text.size(), tokens.data(), tokens.size(), false, true);
        tokens.resize(count > 0 ? count : 0);
        return tokens;
    }
    // True when the closing marker still fits before the output limit. When false the caller keeps the block open
    // (tracker and sampler untouched), so the state always matches the text really generated.
    static bool closing_fits(int generated, int maximum_tokens, size_t closing_size) {
        return closing_size > 0 && static_cast<long long>(generated) + 1 + static_cast<long long>(closing_size) < maximum_tokens;
    }
    void close() { open_ = false; closed_ = true; deferred_ = 0; }
    bool inside() const { return open_ && !closed_; }
    // Reasoning tokens still allowed (at least 1) while a budgeted block is open, otherwise unbounded. Caps a speculative batch so
    // the token that spends the budget is the last one handed out and the close lands exactly where plain decoding closes it.
    int left() const { return inside() && budget_ > 0 ? (budget_ > used_ ? budget_ - used_ : 1) : INT_MAX; }
    // True while the generated text ends inside a multi-byte UTF-8 character (byte-fallback tokens), at most three
    // times in a row: closing there would leave a broken character in the reasoning and in the KV cache.
    bool defer() {
        if (deferred_ >= 3 || !incomplete_utf8(tail_)) return false;
        ++deferred_; return true;
    }
    static bool incomplete_utf8(const std::string &text) {
        for (size_t back = 1; back <= 4 && back <= text.size(); ++back) {
            const auto byte = static_cast<unsigned char>(text[text.size() - back]);
            if ((byte & 0xC0) == 0x80) continue;
            return (byte >= 0xF0 ? 4u : byte >= 0xE0 ? 3u : byte >= 0xC0 ? 2u : 1u) > back;
        }
        return false;
    }
private:
    int budget_, used_ = 0, deferred_ = 0;
    bool open_ = false, seen_ = false, closed_ = false;
    std::string tail_;
};

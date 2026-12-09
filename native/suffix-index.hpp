#pragma once
// Suffix drafter in the spirit of SuffixDecoding: an index over a token corpus (earlier conversations of the same user
// followed by the current context) proposes the continuation of the longest earlier match of the context's suffix.
// Every earlier occurrence of the matched suffix votes (weighted by how far the match extends backwards, newest first),
// so each drafted token carries a confidence: the share of the votes that agree with it. No model, no extra weights.
#include "llama.h"
#include <cstdint>
#include <unordered_map>
#include <vector>

struct SuffixDraft {
    std::vector<llama_token> tokens;
    std::vector<float> confidence;  // confidence[i] = estimated probability that tokens[i] is accepted given tokens[0..i-1]
    int order = 0;                  // length of the matched suffix, 0 when nothing matched
};

class SuffixIndex {
public:
    static constexpr int kOrders = 7;
    explicit SuffixIndex(size_t capacity = 32768) : capacity_(capacity) {}
    size_t size() const { return text_.size(); }
    void append(llama_token token);
    void append(const std::vector<llama_token> &tokens) { for (auto t : tokens) append(t); }
    void separator() { append(kSeparator); }       // conversation boundary: no match spans it
    // Makes room for `extra` more appends without compaction (which would shift every position): compacts now if needed.
    void reserve(size_t extra);
    void truncate(size_t length);                  // drops the tail (rolled-back or replaced context)
    // Continuation of the context's suffix, empty when no match. `avoid`: a first token that must not be proposed
    // (the second branch of a tree draft).
    SuffixDraft draft(int max_length, llama_token avoid = kSeparator) const;

    static constexpr llama_token kSeparator = -1;

private:
    using Table = std::unordered_map<uint64_t, std::vector<uint32_t>>;  // window hash -> continuation positions
    uint64_t window_key(size_t end, int order) const;  // hash of text_[end-order, end)
    void index(size_t end);
    void unindex(size_t end);
    void compact(size_t keep_tokens);

    size_t capacity_;
    std::vector<llama_token> text_;
    std::vector<uint32_t> run_;  // tokens since the last separator, at each position (inclusive)
    Table tables_[kOrders];
};

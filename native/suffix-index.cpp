#include "suffix-index.hpp"
#include <algorithm>

namespace {
constexpr int kOrderLengths[SuffixIndex::kOrders] = {2, 3, 4, 6, 8, 12, 16};
constexpr size_t kMaxCandidates = 48;  // newest matches examined per query
constexpr int kMaxExtend = 16;         // backwards extension beyond the matched order that still adds weight
#ifndef SUFFIX_PRIOR
#define SUFFIX_PRIOR 0.5f
#endif
constexpr float kPrior = SUFFIX_PRIOR;  // vote mass of the unseen alternatives, relative to the match order
}  // namespace

uint64_t SuffixIndex::window_key(size_t end, int order) const {
    uint64_t h = 1469598103934665603ull ^ static_cast<uint64_t>(order);
    for (size_t i = end - static_cast<size_t>(order); i < end; ++i) h = (h ^ static_cast<uint32_t>(text_[i])) * 1099511628211ull;
    return h;
}

void SuffixIndex::index(size_t end) {  // `end` = text_.size() after the append: windows ending at end-1
    for (int o = 0; o < kOrders; ++o)
        if (run_[end - 1] >= static_cast<uint32_t>(kOrderLengths[o])) tables_[o][window_key(end, kOrderLengths[o])].push_back(static_cast<uint32_t>(end));
}

void SuffixIndex::unindex(size_t end) {
    for (int o = 0; o < kOrders; ++o) {
        if (run_[end - 1] < static_cast<uint32_t>(kOrderLengths[o])) continue;
        auto it = tables_[o].find(window_key(end, kOrderLengths[o]));
        if (it == tables_[o].end()) continue;
        it->second.pop_back();
        if (it->second.empty()) tables_[o].erase(it);
    }
}

void SuffixIndex::append(llama_token token) {
    if (text_.size() >= capacity_ + capacity_ / 4) compact(capacity_);
    text_.push_back(token);
    run_.push_back(token == kSeparator ? 0 : (run_.empty() ? 0 : run_.back()) + 1);
    index(text_.size());
}

void SuffixIndex::truncate(size_t length) {
    while (text_.size() > length) { unindex(text_.size()); text_.pop_back(); run_.pop_back(); }
}

void SuffixIndex::reserve(size_t extra) {
    const size_t limit = capacity_ + capacity_ / 4;  // append compacts at this size
    if (text_.size() + extra < limit) return;
    compact(std::min(capacity_, limit - std::min(extra + 1, limit)));
}

void SuffixIndex::compact(size_t keep_tokens) {  // forgets the oldest tokens and rebuilds (amortised over capacity/4 appends)
    keep_tokens = std::min(keep_tokens, text_.size());
    std::vector<llama_token> keep(text_.end() - static_cast<long>(keep_tokens), text_.end());
    text_.clear(); run_.clear();
    for (auto &table : tables_) table.clear();
    for (auto t : keep) append(t);
}

SuffixDraft SuffixIndex::draft(int max_length, llama_token avoid) const {
    SuffixDraft result;
    const size_t size = text_.size();
    if (size == 0 || max_length <= 0) return result;
    for (int o = kOrders - 1; o >= 0 && result.tokens.empty(); --o) {
        const size_t n = static_cast<size_t>(kOrderLengths[o]);
        if (run_[size - 1] < n) continue;
        const auto it = tables_[o].find(window_key(size, kOrderLengths[o]));
        if (it == tables_[o].end()) continue;
        struct Candidate { size_t next; float weight; };
        std::vector<Candidate> active;
        for (auto p = it->second.rbegin(); p != it->second.rend() && active.size() < kMaxCandidates; ++p) {
            if (*p >= size || !std::equal(text_.end() - static_cast<long>(n), text_.end(), text_.begin() + *p - static_cast<long>(n))) continue;
            size_t extra = 0;  // how much further back the two contexts agree
            while (extra < kMaxExtend && *p > n + extra && text_[*p - n - extra - 1] == text_[size - n - extra - 1] &&
                   text_[size - n - extra - 1] != kSeparator) ++extra;
            active.push_back({*p, 1.0f + static_cast<float>(extra) / 4.0f});
        }
        for (int depth = 0; depth < max_length && !active.empty(); ++depth) {
            std::vector<std::pair<llama_token, float>> votes;
            float total = 0;
            for (const auto &c : active) {
                if (c.next + static_cast<size_t>(depth) >= size) continue;
                const llama_token t = text_[c.next + static_cast<size_t>(depth)];
                if (t == kSeparator || (depth == 0 && t == avoid)) continue;
                total += c.weight;
                auto v = std::find_if(votes.begin(), votes.end(), [t](const auto &e) { return e.first == t; });
                if (v == votes.end()) votes.emplace_back(t, c.weight); else v->second += c.weight;
            }
            if (votes.empty()) break;
            const auto best = std::max_element(votes.begin(), votes.end(), [](const auto &a, const auto &b) { return a.second < b.second; });
            result.tokens.push_back(best->first);
            result.confidence.push_back(best->second / (total + 1.0f / (kPrior * static_cast<float>(n))));
            active.erase(std::remove_if(active.begin(), active.end(), [&](const Candidate &c) {
                return c.next + static_cast<size_t>(depth) >= size || text_[c.next + static_cast<size_t>(depth)] != best->first; }), active.end());
        }
        result.order = static_cast<int>(n);
    }
    return result;
}

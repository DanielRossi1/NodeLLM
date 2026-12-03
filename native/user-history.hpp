#pragma once
// Per-user drafting corpora (suffix-index.hpp), keyed by the opaque cache owner. Draft hits depend on what one user
// wrote earlier, so a corpus is never shared: an index per owner, a bounded number of owners (least recently used
// is evicted), a bounded token capacity per owner. Lives in the Engine, so unloading the model clears everything.
#include "suffix-index.hpp"
#include <list>
#include <memory>
#include <string>
#include <utility>

class UserHistories {
public:
    explicit UserHistories(size_t max_users = 4, size_t tokens_per_user = 16384)
        : max_users_(max_users), tokens_per_user_(tokens_per_user) {}

    // Index of `owner`, created on first use. nullptr (private per-request index, no history) for an empty owner and
    // for a context above half the capacity: compaction mid-request would shift the context's position in the corpus.
    SuffixIndex *of(const std::string &owner, size_t context_tokens = 0) {
        if (owner.empty() || max_users_ == 0 || context_tokens * 2 > tokens_per_user_) return nullptr;
        for (auto it = users_.begin(); it != users_.end(); ++it) {
            if (it->first != owner) continue;
            users_.splice(users_.begin(), users_, it);  // most recently used first
            return users_.front().second.get();
        }
        users_.emplace_front(owner, std::make_unique<SuffixIndex>(tokens_per_user_));
        if (users_.size() > max_users_) users_.pop_back();
        return users_.front().second.get();
    }
    size_t users() const { return users_.size(); }
    void clear() { users_.clear(); }

private:
    size_t max_users_, tokens_per_user_;
    std::list<std::pair<std::string, std::unique_ptr<SuffixIndex>>> users_;
};

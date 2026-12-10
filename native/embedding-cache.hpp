#pragma once
// Projector output of recent images, so a later step of the same chat decodes the image without running the encoder again.
// Bounded by bytes (least recently used goes first); an entry larger than the bound is never stored. Pure: no mtmd or llama types.
// The key names everything the embeddings depend on (see embedding_key): the cache lives inside the VisionContext, so it is freed
// with the projector and a different projector or token cap can never read these values.
#include <cstddef>
#include <list>
#include <string>
#include <unordered_map>
#include <vector>

/** Scope: projector file and token cap; id: content hash of the prepared image; tokens/positions: the chunk the encoder filled. */
inline std::string embedding_key(const std::string &scope, const std::string &id, size_t tokens, int positions) {
    return scope + '\n' + id + '\n' + std::to_string(tokens) + '\n' + std::to_string(positions);
}

class EmbeddingCache {
public:
    static constexpr size_t kDefaultBytes = 32u << 20;
    explicit EmbeddingCache(size_t capacity = kDefaultBytes) : capacity_(capacity) {}

    /** 0 turns the cache off and frees every entry. */
    void set_capacity(size_t bytes) { capacity_ = bytes; evict(); }
    size_t capacity() const { return capacity_; }
    size_t bytes() const { return bytes_; }
    size_t entries() const { return order_.size(); }

    /** The stored values (now the most recent), or null. */
    std::vector<float> *find(const std::string &key) {
        const auto found = index_.find(key);
        if (found == index_.end()) return nullptr;
        order_.splice(order_.begin(), order_, found->second);
        return &found->second->values;
    }

    bool put(const std::string &key, std::vector<float> values) {
        const size_t size = values.size() * sizeof(float);
        if (key.empty() || size == 0 || size > capacity_) return false;
        erase(key);
        order_.push_front(Entry{key, std::move(values)});
        index_[key] = order_.begin();
        bytes_ += size;
        evict();
        return true;
    }

    void clear() { order_.clear(); index_.clear(); bytes_ = 0; }

private:
    struct Entry { std::string key; std::vector<float> values; };
    void erase(const std::string &key) {
        const auto found = index_.find(key);
        if (found == index_.end()) return;
        bytes_ -= found->second->values.size() * sizeof(float);
        order_.erase(found->second);
        index_.erase(found);
    }
    void evict() {
        while (bytes_ > capacity_ && !order_.empty()) erase(order_.back().key);
    }
    size_t capacity_;
    size_t bytes_ = 0;
    std::list<Entry> order_;
    std::unordered_map<std::string, std::list<Entry>::iterator> index_;
};

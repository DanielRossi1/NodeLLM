#pragma once
// RAM copies of the KV state of a stable prompt prefix (system message, tools, skills), see docs/prompt-cache.md.
// Pure: the state bytes come from llama (prefix-snapshot-llama.cpp); this store only keeps, matches and evicts them.
#include <algorithm>
#include <cstddef>
#include <cstdio>
#include <cstdint>
#include <string>
#include <vector>

/** Snapshots shorter than this are not worth a copy; the prompt is decoded again. */
constexpr size_t kMinimumPrefixTokens = 32;
/** RAM budget for prefix copies; MiniCPM5 F16 with a 1300-token prefix needs about 56 MiB. */
constexpr size_t kPrefixMemoryBytes = size_t{96} << 20;
/** Disk budget for the files under prompt-cache/, least recently used removed first (prefix-snapshot-file.cpp). */
constexpr uint64_t kPrefixDiskBytes = uint64_t{256} << 20;

/** One log line per save: tokens, state bytes and where the copy went, so a size or cap problem shows in logcat. */
inline std::string prefix_save_line(size_t tokens, size_t bytes, bool in_ram, bool on_disk, size_t ram_cap) {
    char text[200];
    std::snprintf(text, sizeof text, "Prefix snapshot saved: tokens=%zu bytes=%zu ram=%s disk=%s ram_cap=%zu", tokens, bytes,
                  in_ram ? "stored" : "refused", on_disk ? "stored" : "none", ram_cap);
    return text;
}

/** Save line of the mapped disk tier: no RAM copy is made, the page cache holds the file reclaimably. */
inline std::string prefix_save_line_mapped(size_t tokens, size_t bytes) {
    char text[200];
    std::snprintf(text, sizeof text, "Prefix snapshot saved: tokens=%zu bytes=%zu disk=mapped ram=page-cache", tokens, bytes);
    return text;
}

struct PrefixSnapshot {
    std::string key;             // owner, KV format, context and batch: a snapshot never leaves its key
    std::vector<int32_t> tokens; // exact prefix the state was produced from
    std::vector<uint8_t> state;  // llama sequence state (llama_state_seq_get_data_ext)
};

/** Byte-capped LRU of prefix snapshots. A snapshot larger than the cap is refused, never truncated. */
class PrefixSnapshotStore {
public:
    explicit PrefixSnapshotStore(size_t capacity_bytes) : capacity_(capacity_bytes) {}

    /** Snapshot with the same key and exact tokens, or nullptr. Valid until the next put or clear. */
    const PrefixSnapshot *find(const std::string &key, const std::vector<int32_t> &tokens) {
        for (auto &entry : entries_) {
            if (entry.snapshot.key == key && entry.snapshot.tokens == tokens) {
                entry.stamp = ++clock_;
                return &entry.snapshot;
            }
        }
        return nullptr;
    }

    /** Stores [snapshot] after evicting least recently used entries; false when it alone exceeds the capacity. */
    bool put(PrefixSnapshot snapshot) {
        const size_t size = footprint(snapshot);
        if (size > capacity_) return false;
        drop_key_and_tokens(snapshot.key, snapshot.tokens);
        while (!entries_.empty() && bytes_ + size > capacity_) evict_oldest();
        bytes_ += size;
        entries_.push_back({std::move(snapshot), ++clock_});
        return true;
    }

    void clear() { entries_.clear(); bytes_ = 0; }
    size_t bytes() const { return bytes_; }
    size_t entries() const { return entries_.size(); }

private:
    struct Entry { PrefixSnapshot snapshot; uint64_t stamp; };
    static size_t footprint(const PrefixSnapshot &snapshot) {
        return snapshot.state.size() + snapshot.tokens.size() * sizeof(int32_t) + snapshot.key.size();
    }
    void drop_key_and_tokens(const std::string &key, const std::vector<int32_t> &tokens) {
        const auto same = [&](const Entry &entry) { return entry.snapshot.key == key && entry.snapshot.tokens == tokens; };
        for (auto it = entries_.begin(); it != entries_.end();) {
            if (same(*it)) { bytes_ -= footprint(it->snapshot); it = entries_.erase(it); } else ++it;
        }
    }
    void evict_oldest() {
        auto oldest = std::min_element(entries_.begin(), entries_.end(),
            [](const Entry &a, const Entry &b) { return a.stamp < b.stamp; });
        bytes_ -= footprint(oldest->snapshot);
        entries_.erase(oldest);
    }

    std::vector<Entry> entries_;
    size_t capacity_;
    size_t bytes_ = 0;
    uint64_t clock_ = 0;
};

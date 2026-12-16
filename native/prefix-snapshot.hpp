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
/** Disk budget bounds for the files under prompt-cache/ (see prefix_disk_budget). The floor is the former fixed budget; the
 *  ceiling holds several full-state copies of a 4B model (about 95-106 MB each on device), one per distinct stable boundary. */
constexpr uint64_t kPrefixDiskMinBytes = uint64_t{256} << 20;
constexpr uint64_t kPrefixDiskMaxBytes = uint64_t{1} << 30;
/** The cache may take one eighth of the space that is available to it (free bytes plus the bytes it already occupies). */
constexpr uint64_t kPrefixDiskShareDivisor = 8;

/** Disk budget for the snapshot files: a share of the space available to the cache, clamped to [kPrefixDiskMinBytes,
 *  kPrefixDiskMaxBytes]. [free_bytes] is free space on the volume, [cache_bytes] what the snapshot files already use; the
 *  cache's own bytes count as available so the budget does not shrink just because the cache filled the disk. Saturating. */
inline uint64_t prefix_disk_budget(uint64_t free_bytes, uint64_t cache_bytes) {
    const uint64_t available = free_bytes > UINT64_MAX - cache_bytes ? UINT64_MAX : free_bytes + cache_bytes;
    return std::clamp(available / kPrefixDiskShareDivisor, kPrefixDiskMinBytes, kPrefixDiskMaxBytes);
}

/** One log line per eviction: [file] is the snapshot's hashed file name (its tokens are not kept in the name), so a future miss
 *  shows which copy the budget removed and how much room it left. */
inline std::string prefix_evict_line(const std::string &file, uint64_t bytes, uint64_t budget, uint64_t used) {
    return "Prefix snapshot evicted: tokens=" + file + ", bytes=" + std::to_string(bytes) + ", budget=" + std::to_string(budget) +
           ", used=" + std::to_string(used);
}

/** One log line per save: tokens, state bytes and where the copy went, so a size or cap problem shows in logcat. */
inline std::string prefix_save_line(size_t tokens, size_t bytes, bool in_ram, bool on_disk, size_t ram_cap) {
    char text[200];
    std::snprintf(text, sizeof text, "Prefix snapshot saved: tokens=%zu bytes=%zu ram=%s disk=%s ram_cap=%zu", tokens, bytes,
                  in_ram ? "stored" : "refused", on_disk ? "stored" : "none", ram_cap);
    return text;
}

/** Save line of the mapped disk tier: no RAM copy is made, the page cache holds the file reclaimably. [budget] is the disk budget
 *  in force and [used] the bytes the snapshot directory uses after pruning, so the budget value is visible on every save. */
inline std::string prefix_save_line_mapped(size_t tokens, size_t bytes, uint64_t budget, uint64_t used) {
    char text[240];
    std::snprintf(text, sizeof text,
                  "Prefix snapshot saved: tokens=%zu bytes=%zu disk=mapped ram=page-cache budget=%llu used=%llu", tokens, bytes,
                  static_cast<unsigned long long>(budget), static_cast<unsigned long long>(used));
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

    /** The longest snapshot with [key] whose exact tokens are a prefix of [tokens] and longer than [min_tokens]; nullptr when none.
     *  A saved state of n tokens is the state after exactly those n tokens, so restoring it is exact (no partial removal needed). */
    const PrefixSnapshot *find_longest_prefix(const std::string &key, const std::vector<int32_t> &tokens, size_t min_tokens) {
        Entry *best = nullptr;
        for (auto &entry : entries_) {
            const auto &saved = entry.snapshot.tokens;
            if (entry.snapshot.key != key || saved.size() <= min_tokens || saved.size() > tokens.size()) continue;
            if (best && saved.size() <= best->snapshot.tokens.size()) continue;
            if (std::equal(saved.begin(), saved.end(), tokens.begin())) best = &entry;
        }
        if (!best) return nullptr;
        best->stamp = ++clock_;
        return &best->snapshot;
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

    /** True when put would keep a snapshot of these sizes; asked before the state is copied. */
    bool fits(size_t state_bytes, size_t tokens, size_t key_bytes) const {
        return footprint_of(state_bytes, tokens, key_bytes) <= capacity_;
    }

    void clear() { entries_.clear(); bytes_ = 0; }
    size_t bytes() const { return bytes_; }
    size_t entries() const { return entries_.size(); }

private:
    struct Entry { PrefixSnapshot snapshot; uint64_t stamp; };
    static size_t footprint_of(size_t state_bytes, size_t tokens, size_t key_bytes) {
        return state_bytes + tokens * sizeof(int32_t) + key_bytes;
    }
    static size_t footprint(const PrefixSnapshot &snapshot) {
        return footprint_of(snapshot.state.size(), snapshot.tokens.size(), snapshot.key.size());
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

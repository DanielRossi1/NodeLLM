#pragma once
// Runtime guard for the lazily zero-filled KV cache: its pages become resident as tokens arrive, so a long answer can still grow
// the process past what the low-memory killer tolerates. Before a chunk of new tokens the guard compares the bytes those cells
// will touch with MemAvailable; below the reserve the generation stops with a clean LOW_MEMORY instead of being killed.
#include "streaming-budget.hpp"
#include <cstdint>
#include <fstream>
#include <functional>
#include <sstream>
#include <string>

/** RAM kept free after the growth: the compute buffers and the next allocations of the app need it (matches the Kotlin margin order). */
constexpr uint64_t kKvGrowthReserveBytes = 256ull << 20;
/** Tokens between two reads of /proc/meminfo (decode); a prefill chunk is always checked. */
constexpr size_t kKvGrowthPollTokens = 64;

/** Pure rule: growth is allowed when free RAM minus the new bytes still covers the reserve. Unknown free RAM allows it. */
inline bool kv_growth_allowed(std::optional<uint64_t> available, uint64_t delta_bytes, uint64_t reserve = kKvGrowthReserveBytes) {
    if (!available) return true;
    return *available >= delta_bytes && *available - delta_bytes >= reserve;
}

inline std::optional<uint64_t> read_available_memory() {
    std::ifstream meminfo("/proc/meminfo");
    std::stringstream text;
    text << meminfo.rdbuf();
    return parse_mem_available(text.str());
}

class KvGrowthGuard {
public:
    using Reader = std::function<std::optional<uint64_t>()>;
    explicit KvGrowthGuard(uint64_t bytes_per_token, Reader reader = read_available_memory, uint64_t reserve = kKvGrowthReserveBytes)
        : bytes_per_token_(bytes_per_token), reader_(std::move(reader)), reserve_(reserve) {}

    /** True when [tokens] more cells may be written. Decode calls it per token: meminfo is read every kKvGrowthPollTokens. */
    bool allows(size_t tokens) {
        pending_ += tokens;
        if (pending_ < kKvGrowthPollTokens && tokens < kKvGrowthPollTokens) return !stopped_;
        const uint64_t delta = pending_ * bytes_per_token_;
        pending_ = 0;
        if (!kv_growth_allowed(reader_(), delta, reserve_)) stopped_ = true;
        return !stopped_;
    }
    bool stopped() const { return stopped_; }
private:
    uint64_t bytes_per_token_;
    Reader reader_;
    uint64_t reserve_;
    uint64_t pending_ = 0;
    bool stopped_ = false;
};

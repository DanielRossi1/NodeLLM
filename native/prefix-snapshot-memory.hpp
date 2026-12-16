#pragma once
// Free-memory guard for writing a prefix snapshot. A save maps and fills state bytes that the kernel may have to take from other
// apps, so it needs the headroom a KV growth needs: the same rule (kv_growth_allowed) and reserve as kv-growth-guard.hpp.
// Pure: the reader is injected, so host tests need no /proc/meminfo.
#include "kv-growth-guard.hpp"
#include <cstdint>
#include <functional>
#include <optional>
#include <string>

using AvailableMemoryReader = std::function<std::optional<uint64_t>()>;

/** The save decision. A refused save is a normal outcome: the snapshot is skipped and [line] says why (not an error). */
struct SaveMemoryCheck {
    bool allowed;
    std::string line; // empty when allowed
};

inline SaveMemoryCheck prefix_save_memory_check(const AvailableMemoryReader &reader, uint64_t state_bytes,
                                                uint64_t reserve = kKvGrowthReserveBytes) {
    const std::optional<uint64_t> available = reader();
    if (kv_growth_allowed(available, state_bytes, reserve)) return {true, std::string()};
    return {false, "Prefix snapshot save skipped: low memory available=" + std::to_string(*available) +
                   " needed=" + std::to_string(state_bytes + reserve) + " (state=" + std::to_string(state_bytes) +
                   " reserve=" + std::to_string(reserve) + ")"};
}

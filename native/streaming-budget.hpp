#pragma once
// Prefetch budget from the kernel's MemAvailable (/proc/meminfo); parsing is pure so host tests need no device.
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <optional>
#include <string>

/** Parses "MemAvailable:   123 kB" from meminfo text and returns bytes. */
inline std::optional<uint64_t> parse_mem_available(const std::string &meminfo) {
    static const char key[] = "MemAvailable:";
    const auto at = meminfo.find(key);
    if (at == std::string::npos) return std::nullopt;
    char *end = nullptr;
    const unsigned long long kibibytes = std::strtoull(meminfo.c_str() + at + sizeof(key) - 1, &end, 10);
    if (end == meminfo.c_str() + at + sizeof(key) - 1 || kibibytes == 0) return std::nullopt;
    return static_cast<uint64_t>(kibibytes) * 1024u;
}

/**
 * Bytes available for resident and ring weights: MemAvailable minus a fixed safety margin (policy, not a device property)
 * minus the reserve for what is not weights (KV cache and compute allowance, see core StreamingReserve).
 */
inline uint64_t prefetch_budget(std::optional<uint64_t> available, uint64_t margin, uint64_t reserve = 0) {
    if (!available || *available <= margin) return 0;
    const uint64_t free_bytes = *available - margin;
    return reserve >= free_bytes ? 0 : free_bytes - reserve;
}

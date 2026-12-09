// Host check: the KV growth guard stops before free RAM minus the new cells drops below the reserve, and polls meminfo sparingly.
#include "kv-growth-guard.hpp"
#include <cassert>
#include <cstdio>

int main() {
    const uint64_t mib = 1ull << 20;
    assert(kv_growth_allowed(std::nullopt, 1ull << 40));                 // unknown free RAM never blocks
    assert(kv_growth_allowed(1000 * mib, 100 * mib) && kv_growth_allowed(356 * mib, 100 * mib, 256 * mib));
    assert(!kv_growth_allowed(355 * mib, 100 * mib, 256 * mib));          // would leave 255 MiB < reserve
    assert(!kv_growth_allowed(50 * mib, 100 * mib, 0));                   // never more than is free
    int reads = 0;
    uint64_t free_bytes = 2000 * mib;
    KvGrowthGuard guard(1 * mib, [&] { ++reads; return std::optional<uint64_t>(free_bytes); }, 256 * mib);
    for (int token = 0; token < 63; ++token) assert(guard.allows(1));    // decode: below the poll interval, no read
    assert(reads == 0);
    assert(guard.allows(1) && reads == 1);                                // the 64th token polls: 64 MiB of growth, plenty free
    free_bytes = 300 * mib;
    for (int token = 0; token < 63; ++token) assert(guard.allows(1));
    assert(!guard.allows(1) && guard.stopped() && reads == 2);            // 300 - 64 = 236 < 256: stop
    assert(!guard.allows(1) && reads == 2);                               // stays stopped without another read
    KvGrowthGuard prefill(1 * mib, [&] { return std::optional<uint64_t>(free_bytes); }, 256 * mib);
    assert(!prefill.allows(256));                                         // a prefill chunk is checked at once: 300 - 256 < 256
    assert(KvGrowthGuard(1 * mib, [] { return std::optional<uint64_t>(); }).allows(4096));
    std::puts("KV growth guard checks passed");
    return 0;
}

// Host checks for the prefix snapshot save guard (prefix-snapshot-memory.hpp, injected reader). The write path is covered by
// prefix-snapshot-write-tests.cpp. No llama. Run by tools/check-native.sh.
#include "prefix-snapshot-memory.hpp"
#include <cassert>
#include <cstdio>
#include <filesystem>
#include <optional>

namespace fs = std::filesystem;

// The save guard refuses a snapshot that would leave less than the reserve; the reader is injected (no /proc/meminfo).
static void save_memory_guard_checks() {
    constexpr uint64_t mib = uint64_t{1} << 20;
    const auto reader = [](std::optional<uint64_t> available) { return [available] { return available; }; };
    const SaveMemoryCheck refused = prefix_save_memory_check(reader(300 * mib), 147 * mib); // 153 MiB left < 256 MiB reserve
    assert(!refused.allowed && refused.line == "Prefix snapshot save skipped: low memory available=314572800 needed=422576128 "
                                                "(state=154140672 reserve=268435456)");
    assert(prefix_save_memory_check(reader(356 * mib), 100 * mib).allowed && !prefix_save_memory_check(reader(355 * mib), 100 * mib).allowed);
    assert(prefix_save_memory_check(reader(std::nullopt), uint64_t{1} << 40).allowed && prefix_save_memory_check(reader(2600 * mib), 147 * mib).line.empty());
}

int main() {
    save_memory_guard_checks();
    std::puts("Prefix snapshot guard checks passed: save refused below the reserve, injected reader");
}

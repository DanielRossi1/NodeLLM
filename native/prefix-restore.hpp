#pragma once
// Decides where a stable prefix comes from: the longest saved copy (RAM or disk) whose exact tokens are a prefix of the
// prompt. Pure (no llama): the steps are injected.
#include <cstddef>
#include <string>
#include <vector>

/** Where a restored prefix came from; the value is reported to Kotlin (GenerationStats.prefix_source). */
enum class PrefixSource : int { None = 0, Memory = 1, Disk = 2 };

/** One copy attempt. Failed means the copy was found but the context could not take it, so the context is now empty. */
enum class RestoreStep { Missing, Restored, Failed };

/** [disk_issue]: why a disk copy was not used (empty when it was used or absent); logged by the engine. */
struct RestoreResult { PrefixSource source = PrefixSource::None; size_t reused = 0; std::string disk_issue; };

/**
 * Tries the saved copies longest first: the RAM copy of [ram_tokens] tokens (0: none) and the disk copies of [disk_tokens] tokens,
 * which must be in descending order and all longer than [reused]. A tie goes to RAM. A hit reports the copy's length as reused.
 * A miss keeps [reused] tokens that are already in the context; only a failed restore (which empties the context) drops them to 0.
 * [disk](index) attempts the disk copy at that index of [disk_tokens].
 */
template <typename Ram, typename Disk>
RestoreResult restore_longest_first(size_t reused, size_t ram_tokens, const std::vector<size_t> &disk_tokens, Ram &&ram, Disk &&disk) {
    size_t kept = reused, next = 0;
    bool ram_pending = ram_tokens > reused;
    while (ram_pending || next < disk_tokens.size()) {
        const bool from_ram = ram_pending && (next == disk_tokens.size() || ram_tokens >= disk_tokens[next]);
        if (from_ram) {
            ram_pending = false;
            const RestoreStep step = ram();
            if (step == RestoreStep::Restored) return {PrefixSource::Memory, ram_tokens, {}};
            if (step == RestoreStep::Failed) kept = 0;
            continue;
        }
        const size_t index = next++;
        const RestoreStep step = disk(index);
        if (step == RestoreStep::Restored) return {PrefixSource::Disk, disk_tokens[index], {}};
        if (step == RestoreStep::Failed) kept = 0;
    }
    return {PrefixSource::None, kept, {}};
}

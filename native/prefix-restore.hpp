#pragma once
// Decides where a stable prefix comes from: RAM copy, disk copy, or nothing. Pure (no llama): the steps are injected.
#include <cstddef>
#include <string>

/** Where a restored prefix came from; the value is reported to Kotlin (GenerationStats.prefix_source). */
enum class PrefixSource : int { None = 0, Memory = 1, Disk = 2 };

/** One copy attempt. Failed means the copy was found but the context could not take it, so the context is now empty. */
enum class RestoreStep { Missing, Restored, Failed };

/** [disk_issue]: why the disk copy was not used (empty when it was used or absent); logged by the engine. */
struct RestoreResult { PrefixSource source = PrefixSource::None; size_t reused = 0; std::string disk_issue; };

/**
 * Tries the RAM copy, then the disk copy. A hit reports the whole [boundary] as reused. A miss keeps [reused] tokens that
 * are already in the context; only a failed restore (which empties the context) drops them to 0.
 */
template <typename Ram, typename Disk>
RestoreResult restore_first(size_t reused, size_t boundary, Ram &&ram, Disk &&disk) {
    const RestoreStep first = ram();
    if (first == RestoreStep::Restored) return {PrefixSource::Memory, boundary, {}};
    const RestoreStep second = disk();
    if (second == RestoreStep::Restored) return {PrefixSource::Disk, boundary, {}};
    const bool emptied = first == RestoreStep::Failed || second == RestoreStep::Failed;
    return {PrefixSource::None, emptied ? 0 : reused, {}};
}

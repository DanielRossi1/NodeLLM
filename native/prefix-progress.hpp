#pragma once
// Progressive prefix snapshots. A warm-up saves the stable prefix at the end of each chunk the Kotlin scheduler asks for (a
// multiple of kPrefixStepTokens, see PrefixWarmupSchedule.CHUNK_TOKENS). Restores take the longest saved copy whose tokens start
// the prompt (prefix-restore.hpp), so an interrupted warm-up resumes from the last saved chunk. Pure: the llama work stays in
// prefix-snapshot-engine.cpp.
#include <cstddef>

/** Must equal PrefixWarmupSchedule.CHUNK_TOKENS in core (the Kotlin scheduler and this restore order agree on the chunks). */
constexpr size_t kPrefixStepTokens = 1024;

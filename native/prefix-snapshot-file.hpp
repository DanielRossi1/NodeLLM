#pragma once
// Disk copies of prefix snapshots under prompt-cache/. File names are hashes: no owner or prompt text reaches the path.
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-map.hpp"
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

/** File for [key] and [tokens] of model [model_tag] (a hex tag chosen by the app, see PromptCacheFiles.kt). */
std::string prefix_file_path(const std::string &directory, const std::string &model_tag, const std::string &key,
                             const std::vector<int32_t> &tokens);
/** Writes through a temporary file and a rename: a failed write leaves any previous file intact. */
bool write_prefix_file(const std::string &path, const PrefixSnapshot &snapshot);
/** Same file, but the state region is filled in place by [fill] (it receives the mapped bytes, [state_size] long): no heap copy. */
bool write_prefix_file_with(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                            uint64_t state_size, const std::function<bool(uint8_t *)> &fill);
/** Outcome of reading a disk copy: None (state filled), Absent (no file, a plain miss), Unreadable (the file exists but could not be
 *  opened or mapped, e.g. EMFILE: a miss that keeps the file) or Invalid (corrupt or foreign: deleted, see the detail). */
enum class PrefixFileIssue { None, Absent, Unreadable, Invalid };
/** A validated, mapped snapshot: [state] points into the file mapping and stays valid until [file] is released or destroyed. */
struct MappedPrefixState { prefix_map::ReadMap file; const uint8_t *state = nullptr; size_t size = 0; };
/** Maps [path] and validates it like read_prefix_file; None fills [mapped] and marks the file as recently used (disk LRU). */
PrefixFileIssue map_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                MappedPrefixState &mapped, std::string &detail);
/** Reads [path] and checks magic, key, exact tokens and sizes. An Invalid file is deleted; [detail] names the check that failed. */
PrefixFileIssue read_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                 std::vector<uint8_t> &state, std::string &detail);
/** A saved copy on disk: its file and the number of tokens it covers. */
struct PrefixFileMatch { std::string path; size_t tokens = 0; };
/** Saved copies of [model_tag] under [directory] with [key] whose exact tokens are a prefix of [tokens] and longer than [min_tokens],
 *  longest first. Only the headers are read; a chosen copy is validated in full when it is mapped (map_prefix_file). */
std::vector<PrefixFileMatch> find_prefix_files(const std::string &directory, const std::string &model_tag, const std::string &key,
                                               const std::vector<int32_t> &tokens, size_t min_tokens);
/** Bytes used by the snapshot files in [directory]. */
uint64_t prefix_files_bytes(const std::string &directory);
/** Bytes free on the volume holding [directory], for the disk budget; 0 when the volume cannot be read (the budget then stays at its floor). */
uint64_t free_bytes_of_volume(const std::string &directory);
/** Called once per removed snapshot: its file name, its size and the bytes the directory still uses. */
using PrefixEvictionObserver = std::function<void(const std::string &file, uint64_t bytes, uint64_t used_after)>;
/** Deletes leftover temporaries and the least recently modified snapshots until the total is within [limit]; [keep] survives. */
void prune_prefix_files(const std::string &directory, uint64_t limit, const std::string &keep,
                        const PrefixEvictionObserver &on_evict = nullptr);
/** Deletes every snapshot of [model_tag], e.g. after the model is removed from the library. Returns the files removed. */
int remove_prefix_files_of(const std::string &directory, const std::string &model_tag);

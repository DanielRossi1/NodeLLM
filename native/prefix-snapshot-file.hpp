#pragma once
// Disk copies of prefix snapshots under prompt-cache/. File names are hashes: no owner or prompt text reaches the path.
#include "prefix-snapshot.hpp"
#include <string>
#include <vector>

/** File for [key] and [tokens] of model [model_tag] (a hex tag chosen by the app, see PromptCacheFiles.kt). */
std::string prefix_file_path(const std::string &directory, const std::string &model_tag, const std::string &key,
                             const std::vector<int32_t> &tokens);
/** Writes through a temporary file and a rename: a failed write leaves any previous file intact. */
bool write_prefix_file(const std::string &path, const PrefixSnapshot &snapshot);
/** Outcome of reading a disk copy: None (state filled), Absent (no file, a plain miss) or Invalid (see the detail). */
enum class PrefixFileIssue { None, Absent, Invalid };
/** Reads [path] and checks magic, key, exact tokens and sizes. An Invalid file is deleted; [detail] names the check that failed. */
PrefixFileIssue read_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                 std::vector<uint8_t> &state, std::string &detail);
/** Deletes leftover temporaries and the least recently modified snapshots until the total is within [limit]; [keep] survives. */
void prune_prefix_files(const std::string &directory, uint64_t limit, const std::string &keep);
/** Deletes every snapshot of [model_tag], e.g. after the model is removed from the library. Returns the files removed. */
int remove_prefix_files_of(const std::string &directory, const std::string &model_tag);

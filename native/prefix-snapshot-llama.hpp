#pragma once
// Sequence state of the KV cache (llama_state_seq_*_ext) for one prompt prefix; the only llama calls of the prefix cache.
#include "prefix-restore.hpp"
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-file.hpp"
#include <llama.h>
#include <cstdint>
#include <string>
#include <vector>

/** Copies sequence 0 of [context]. Empty when llama cannot serialize it (the caller then keeps no snapshot). */
std::vector<uint8_t> capture_sequence(llama_context *context);
/** Clears [context] and loads [state] into sequence 0; false when llama rejects the bytes, leaving the context empty. */
bool restore_sequence(llama_context *context, const std::vector<uint8_t> &state);
/** Same from raw bytes, e.g. a mapped snapshot file. */
bool restore_sequence(llama_context *context, const uint8_t *state, size_t size);
/** Serializes sequence 0 of [context] straight into the mapped snapshot file [path] (no heap copy). Returns the state bytes, 0 on failure. */
size_t save_sequence_file(llama_context *context, const std::string &path, const std::string &key, const std::vector<int32_t> &tokens);
/** RAM copy of [key] and [tokens]: restores it into [context] or reports Missing; an unusable copy is a Failed restore. */
RestoreStep restore_from_ram(PrefixSnapshotStore &store, llama_context *context, const std::string &key, const std::vector<int32_t> &tokens);
/** Disk copy under [directory] (empty: none), read through a mapping and not duplicated into RAM. An unusable copy is deleted and
 *  its reason written to [issue]; a copy that llama rejects is a Failed restore, deleted as well. */
RestoreStep restore_from_disk(llama_context *context, const std::string &directory, const std::string &model_tag,
                              const std::string &key, const std::vector<int32_t> &tokens, std::string &issue);
/** Restores RAM, then disk, for a prefix of [boundary] tokens; [reused] tokens already in [context] stay on a miss. */
RestoreResult restore_prefix_copies(PrefixSnapshotStore &store, llama_context *context, const std::string &directory,
                                    const std::string &model_tag, const std::string &key, const std::vector<int32_t> &tokens,
                                    size_t boundary, size_t reused);

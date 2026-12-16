#pragma once
// Sequence state of the KV cache (llama_state_seq_*_ext) for one prompt prefix; the only llama calls of the prefix cache.
#include "prefix-restore.hpp"
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-file.hpp"
#include <llama.h>
#include <cstdint>
#include <string>
#include <vector>

/** Bytes llama would copy for sequence 0 of [context] (0: cannot serialize). Nothing is allocated. */
size_t sequence_state_size(llama_context *context);
/** Copies sequence 0 of [context]. Empty when llama cannot serialize it (the caller then keeps no snapshot). */
std::vector<uint8_t> capture_sequence(llama_context *context);
/** Clears [context] and loads [state] into sequence 0; false when llama rejects the bytes, leaving the context empty. */
bool restore_sequence(llama_context *context, const std::vector<uint8_t> &state);
/** Same from raw bytes, e.g. a mapped snapshot file. */
bool restore_sequence(llama_context *context, const uint8_t *state, size_t size);
/** Serializes sequence 0 of [context] straight into the mapped snapshot file [path] (no heap copy). Returns the state bytes, 0 on failure. */
size_t save_sequence_file(llama_context *context, const std::string &path, const std::string &key, const std::vector<int32_t> &tokens);
/** Disk copy under [directory] (empty: none), read through a mapping and not duplicated into RAM. An unusable copy is deleted and
 *  its reason written to [issue]; a copy that llama rejects is a Failed restore, deleted as well. */
RestoreStep restore_from_disk(llama_context *context, const std::string &directory, const std::string &model_tag,
                              const std::string &key, const std::vector<int32_t> &tokens, std::string &issue);
/** Restores the longest saved copy (RAM or disk) whose exact tokens are a prefix of the first [boundary] tokens and longer than
 *  [reused]; [reused] tokens already in [context] stay on a miss. A copy of n tokens serves a prompt that starts with those n tokens. */
RestoreResult restore_prefix_copies(PrefixSnapshotStore &store, llama_context *context, const std::string &directory,
                                    const std::string &model_tag, const std::string &key, const std::vector<int32_t> &tokens,
                                    size_t boundary, size_t reused);

#include "prefix-snapshot-llama.hpp"
#include "prefix-snapshot-file.hpp"
#include "kv-clear.hpp"
#include <cstdio>
#include <string>

std::vector<uint8_t> capture_sequence(llama_context *context) {
    const size_t size = llama_state_seq_get_size_ext(context, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (size == 0) return {};
    std::vector<uint8_t> state(size);
    if (llama_state_seq_get_data_ext(context, state.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_NONE) != size) return {};
    return state;
}

bool restore_sequence(llama_context *context, const uint8_t *state, size_t size) {
    clear_kv(context);
    if (size == 0) return false;
    const size_t read = llama_state_seq_set_data_ext(context, state, size, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (read == size) return true;
    clear_kv(context, true); // a refused restore may leave partial state
    return false;
}

bool restore_sequence(llama_context *context, const std::vector<uint8_t> &state) {
    return restore_sequence(context, state.data(), state.size());
}

size_t save_sequence_file(llama_context *context, const std::string &path, const std::string &key, const std::vector<int32_t> &tokens) {
    const size_t size = llama_state_seq_get_size_ext(context, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (size == 0) return 0;
    const bool written = write_prefix_file_with(path, key, tokens, size, [&](uint8_t *out) {
        return llama_state_seq_get_data_ext(context, out, size, 0, LLAMA_STATE_SEQ_FLAGS_NONE) == size;
    });
    return written ? size : 0;
}

RestoreStep restore_from_ram(PrefixSnapshotStore &store, llama_context *context, const std::string &key, const std::vector<int32_t> &tokens) {
    const PrefixSnapshot *hit = store.find(key, tokens);
    if (!hit) return RestoreStep::Missing;
    return restore_sequence(context, hit->state) ? RestoreStep::Restored : RestoreStep::Failed;
}

RestoreStep restore_from_disk(llama_context *context, const std::string &directory, const std::string &model_tag,
                              const std::string &key, const std::vector<int32_t> &tokens, std::string &issue) {
    if (directory.empty()) return RestoreStep::Missing;
    const std::string path = prefix_file_path(directory, model_tag, key, tokens);
    MappedPrefixState mapped; // the state is read straight from the mapped file: no heap copy, the page cache is the RAM tier
    std::string detail;
    const PrefixFileIssue read = map_prefix_file(path, key, tokens, mapped, detail);
    if (read == PrefixFileIssue::Absent) return RestoreStep::Missing;
    if (read == PrefixFileIssue::Invalid) { issue = detail; return RestoreStep::Missing; }
    if (!restore_sequence(context, mapped.state, mapped.size)) {
        // Readable but refused by this context: it would fail again on every load, so the save that follows replaces it.
        issue = "context refused " + std::to_string(mapped.size) + " state bytes; file removed";
        mapped.file.release();
        std::remove(path.c_str());
        return RestoreStep::Failed;
    }
    return RestoreStep::Restored;
}

RestoreResult restore_prefix_copies(PrefixSnapshotStore &store, llama_context *context, const std::string &directory,
                                    const std::string &model_tag, const std::string &key, const std::vector<int32_t> &tokens,
                                    size_t boundary, size_t reused) {
    const std::vector<int32_t> prefix(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(boundary));
    std::string issue;
    RestoreResult result = restore_first(reused, boundary,
        [&] { return restore_from_ram(store, context, key, prefix); },
        [&] { return restore_from_disk(context, directory, model_tag, key, prefix, issue); });
    result.disk_issue = std::move(issue);
    return result;
}

#include "prefix-snapshot-llama.hpp"
#include "prefix-snapshot-file.hpp"
#include <cstdio>
#include <string>

std::vector<uint8_t> capture_sequence(llama_context *context) {
    const size_t size = llama_state_seq_get_size_ext(context, 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (size == 0) return {};
    std::vector<uint8_t> state(size);
    if (llama_state_seq_get_data_ext(context, state.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_NONE) != size) return {};
    return state;
}

bool restore_sequence(llama_context *context, const std::vector<uint8_t> &state) {
    llama_memory_clear(llama_get_memory(context), true);
    if (state.empty()) return false;
    const size_t read = llama_state_seq_set_data_ext(context, state.data(), state.size(), 0, LLAMA_STATE_SEQ_FLAGS_NONE);
    if (read == state.size()) return true;
    llama_memory_clear(llama_get_memory(context), true);
    return false;
}

RestoreStep restore_from_ram(PrefixSnapshotStore &store, llama_context *context, const std::string &key, const std::vector<int32_t> &tokens) {
    const PrefixSnapshot *hit = store.find(key, tokens);
    if (!hit) return RestoreStep::Missing;
    return restore_sequence(context, hit->state) ? RestoreStep::Restored : RestoreStep::Failed;
}

RestoreStep restore_from_disk(PrefixSnapshotStore &store, llama_context *context, const std::string &directory,
                              const std::string &model_tag, const std::string &key, const std::vector<int32_t> &tokens, std::string &issue) {
    if (directory.empty()) return RestoreStep::Missing;
    const std::string path = prefix_file_path(directory, model_tag, key, tokens);
    std::vector<uint8_t> state;
    std::string detail;
    const PrefixFileIssue read = read_prefix_file(path, key, tokens, state, detail);
    if (read == PrefixFileIssue::Absent) return RestoreStep::Missing;
    if (read == PrefixFileIssue::Invalid) { issue = detail; return RestoreStep::Missing; }
    if (!restore_sequence(context, state)) {
        // Readable but refused by this context: it would fail again on every load, so the save that follows replaces it.
        issue = "context refused " + std::to_string(state.size()) + " state bytes; file removed";
        std::remove(path.c_str());
        return RestoreStep::Failed;
    }
    store.put(PrefixSnapshot{key, tokens, std::move(state)});
    return RestoreStep::Restored;
}

RestoreResult restore_prefix_copies(PrefixSnapshotStore &store, llama_context *context, const std::string &directory,
                                    const std::string &model_tag, const std::string &key, const std::vector<int32_t> &tokens,
                                    size_t boundary, size_t reused) {
    const std::vector<int32_t> prefix(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(boundary));
    std::string issue;
    RestoreResult result = restore_first(reused, boundary,
        [&] { return restore_from_ram(store, context, key, prefix); },
        [&] { return restore_from_disk(store, context, directory, model_tag, key, prefix, issue); });
    result.disk_issue = std::move(issue);
    return result;
}

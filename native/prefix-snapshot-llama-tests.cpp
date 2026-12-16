// Host test (needs the patched llama build, see tools/streaming-host-tests.sh): a prefix whose KV state was captured
// and restored must give the same logits as decoding the whole prompt, both from RAM and after a disk round trip.
#include "llama.h"
#include "prefix-snapshot-llama-test-util.hpp"
#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-llama.hpp"
#include "prefix-restore.hpp"
#include "streaming-tiny-model.hpp"
#include <filesystem>

namespace fs = std::filesystem;

int main(int argc, char **argv) {
    const std::string dir = argc > 1 ? argv[1] : "build/native-tests/prefix-snapshot-llama";
    fs::remove_all(dir);
    fs::create_directories(dir);
    const std::string model_path = dir + "/tiny.gguf";
    write_tiny_llama(model_path, TinyLlamaShape{});
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    ModelPtr model(llama_model_load_from_file(model_path.c_str(), model_params), llama_model_free);
    expect(model != nullptr, "tiny model loads");
    const int32_t vocab = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
    const std::vector<llama_token> prompt = {5, 9, 13, 2, 7, 11, 3, 17, 20, 4, 8, 1, 6, 10, 12, 14, 15, 16, 18, 19, 21, 22, 23, 24};
    const size_t boundary = 16; // the stable prefix; the rest is the user turn
    const std::vector<llama_token> prefix(prompt.begin(), prompt.begin() + boundary);
    const std::vector<llama_token> rest(prompt.begin() + boundary, prompt.end());

    // Reference: prefix and rest decoded in the same order the engine uses (prefix first, then the rest).
    auto reference = make_context(model.get());
    expect(reference != nullptr, "context initializes");
    expect(llama_decode(reference.get(), llama_batch_get_one(const_cast<llama_token *>(prefix.data()), static_cast<int32_t>(prefix.size()))) == 0, "prefix decode");
    const auto state = capture_sequence(reference.get());
    expect(!state.empty(), "prefix state captures");
    expect(llama_decode(reference.get(), llama_batch_get_one(const_cast<llama_token *>(rest.data()), static_cast<int32_t>(rest.size()))) == 0, "rest decode");
    const auto expected = logits_of(reference.get(), vocab);

    // Full decode in one call must agree too (the prefix split does not change the result).
    auto full = make_context(model.get());
    expect(llama_decode(full.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), static_cast<int32_t>(prompt.size()))) == 0, "full decode");
    const double split_difference = max_difference(expected, logits_of(full.get(), vocab));
    std::printf("  full decode vs split decode: max abs diff %.3g\n", split_difference);
    expect(split_difference <= 1e-5, "split decode matches full decode");

    // RAM path: restore into a fresh context, then decode only the rest.
    auto restored = make_context(model.get());
    expect(restore_sequence(restored.get(), state), "state restores");
    expect(llama_decode(restored.get(), llama_batch_get_one(const_cast<llama_token *>(rest.data()), static_cast<int32_t>(rest.size()))) == 0, "rest after restore");
    const double ram_difference = max_difference(expected, logits_of(restored.get(), vocab));
    std::printf("  restored (RAM) vs full decode: max abs diff %.3g\n", ram_difference);
    expect(ram_difference <= 1e-5, "restored prefix matches full decode");

    // Disk path: write, read back with the same key and tokens, restore, decode the rest.
    PrefixSnapshot snapshot{"owner|1|128|64|64", prefix, state};
    const std::vector<int32_t> stored(prefix.begin(), prefix.end());
    const auto path = prefix_file_path(dir, "0123abcd", snapshot.key, stored);
    expect(write_prefix_file(path, snapshot), "snapshot file writes");
    std::vector<uint8_t> loaded;
    std::string detail;
    expect(read_prefix_file(path, snapshot.key, stored, loaded, detail) == PrefixFileIssue::None && loaded == state, "snapshot file reads back");
    auto from_disk = make_context(model.get());
    expect(restore_sequence(from_disk.get(), loaded), "disk state restores");
    expect(llama_decode(from_disk.get(), llama_batch_get_one(const_cast<llama_token *>(rest.data()), static_cast<int32_t>(rest.size()))) == 0, "rest after disk restore");
    const double disk_difference = max_difference(expected, logits_of(from_disk.get(), vocab));
    std::printf("  restored (disk) vs full decode: max abs diff %.3g\n", disk_difference);
    expect(disk_difference <= 1e-5, "disk-restored prefix matches full decode");

    // Corrupt state is refused, and the context is left empty rather than half-written.
    auto damaged = make_context(model.get());
    auto bad = state; bad.resize(bad.size() / 2);
    expect(!restore_sequence(damaged.get(), bad), "truncated state is refused");
    expect(llama_memory_seq_pos_max(llama_get_memory(damaged.get()), 0) < 0, "refused state leaves the context empty");

    // Restore decisions of the engine (restore_prefix_copies): a miss keeps the reused KV, a hit restores, a failed restore empties.
    const std::string key = "owner|1|128|64|64";
    const std::vector<int32_t> stable(prompt.begin(), prompt.begin() + 20);
    auto decode_from = [&](llama_context *ctx, size_t from) {
        return llama_decode(ctx, llama_batch_get_one(const_cast<llama_token *>(prompt.data() + from), static_cast<int32_t>(prompt.size() - from))) == 0;
    };
    auto kept = make_context(model.get());
    expect(llama_decode(kept.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 16)) == 0, "reused tokens decode");
    PrefixSnapshotStore none(kPrefixMemoryBytes);
    const auto missed = restore_prefix_copies(none, kept.get(), "", "", key, stable, 20, 16);
    expect(missed.source == PrefixSource::None && missed.reused == 16, "a miss keeps the reused tokens");
    expect(llama_memory_seq_pos_max(llama_get_memory(kept.get()), 0) == 15, "a miss leaves the reused KV in place");
    expect(decode_from(kept.get(), 16), "decode after a kept miss");
    const double miss_difference = max_difference(expected, logits_of(kept.get(), vocab));
    std::printf("  kept reuse after a miss vs full decode: max abs diff %.3g\n", miss_difference);
    expect(miss_difference <= 1e-5, "kept reuse matches full decode");

    auto primed = make_context(model.get());
    expect(llama_decode(primed.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 20)) == 0, "stable prefix decodes");
    const auto stable_state = capture_sequence(primed.get());
    PrefixSnapshotStore ram(kPrefixMemoryBytes);
    expect(ram.put(PrefixSnapshot{key, stable, stable_state}), "stable snapshot fits in RAM");
    auto hit = make_context(model.get());
    expect(llama_decode(hit.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 5)) == 0, "unrelated KV decodes");
    const auto found = restore_prefix_copies(ram, hit.get(), "", "", key, stable, 20, 0);
    expect(found.source == PrefixSource::Memory && found.reused == 20, "a RAM hit restores the stable prefix");
    expect(decode_from(hit.get(), 20), "decode after a RAM hit");
    const double hit_difference = max_difference(expected, logits_of(hit.get(), vocab));
    std::printf("  RAM hit vs full decode: max abs diff %.3g\n", hit_difference);
    expect(hit_difference <= 1e-5, "RAM hit matches full decode");

    // The longest saved prefix: the 20-token copy serves a 24-token prompt, and a copy longer than the boundary is never used.
    auto longer = make_context(model.get());
    expect(llama_decode(longer.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 5)) == 0, "unrelated KV decodes");
    const auto longest = restore_prefix_copies(ram, longer.get(), "", "", key, prompt, prompt.size(), 0);
    expect(longest.source == PrefixSource::Memory && longest.reused == stable.size(), "the longest saved prefix serves a longer prompt");
    expect(decode_from(longer.get(), stable.size()), "decode after the longest saved prefix");
    const double longest_difference = max_difference(expected, logits_of(longer.get(), vocab));
    std::printf("  longest saved prefix vs full decode: max abs diff %.3g\n", longest_difference);
    expect(longest_difference <= 1e-5, "longest saved prefix matches full decode");
    auto shorter = make_context(model.get());
    const auto too_long = restore_prefix_copies(ram, shorter.get(), "", "", key, prompt, stable.size() - 1, 0);
    expect(too_long.source == PrefixSource::None && too_long.reused == 0, "a copy longer than the boundary is not restored");

    PrefixSnapshotStore damaged_store(kPrefixMemoryBytes);
    auto truncated = stable_state; truncated.resize(truncated.size() / 2);
    expect(damaged_store.put(PrefixSnapshot{key, stable, truncated}), "damaged snapshot is stored");
    auto broken = make_context(model.get());
    expect(llama_decode(broken.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 16)) == 0, "context decodes before a failed restore");
    const auto failed = restore_prefix_copies(damaged_store, broken.get(), "", "", key, stable, 20, 16);
    expect(failed.source == PrefixSource::None && failed.reused == 0, "a failed restore reports no reuse");
    expect(llama_memory_seq_pos_max(llama_get_memory(broken.get()), 0) < 0, "a failed restore leaves the context empty");
    // A disk copy that is well formed but refused by llama: no reuse, the reason is reported, and the file is replaced.
    const std::string disk_dir = dir + "/disk";
    fs::create_directories(disk_dir);
    const auto disk_path = prefix_file_path(disk_dir, "a1b2", key, stable);
    expect(write_prefix_file(disk_path, PrefixSnapshot{key, stable, truncated}), "refused disk copy is written");
    auto refused = make_context(model.get());
    expect(llama_decode(refused.get(), llama_batch_get_one(const_cast<llama_token *>(prompt.data()), 16)) == 0, "context decodes before a refused disk copy");
    PrefixSnapshotStore disk_only(kPrefixMemoryBytes);
    const auto refused_copy = restore_prefix_copies(disk_only, refused.get(), disk_dir, "a1b2", key, stable, 20, 16);
    expect(refused_copy.source == PrefixSource::None && refused_copy.reused == 0, "a refused disk copy reports no reuse");
    expect(refused_copy.disk_issue.rfind("context refused ", 0) == 0 && !fs::exists(disk_path), "a refused disk copy is named and removed");
    fs::remove_all(dir);
    std::puts("Prefix snapshot llama checks passed: RAM and disk restores match full decode within 1e-5; damaged state refused; a miss keeps reuse, a hit restores, a failed restore empties");
}

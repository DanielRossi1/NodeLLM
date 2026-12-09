// Host checks for the RAM store and the disk format of prefix snapshots (no llama): cap, LRU, exact matching,
// validation on read, pruning and removal by model tag. Run by tools/check.sh.
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-file.hpp"
#include <cassert>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <chrono>

namespace fs = std::filesystem;

static PrefixSnapshot snap(const std::string &key, std::vector<int32_t> tokens, size_t state_bytes, uint8_t fill = 7) {
    return PrefixSnapshot{key, std::move(tokens), std::vector<uint8_t>(state_bytes, fill)};
}

static void store_checks() {
    PrefixSnapshotStore store(1000);
    assert(store.put(snap("alice", {1, 2, 3}, 300)));
    assert(store.find("alice", {1, 2, 3}) != nullptr);
    assert(store.find("alice", {1, 2}) == nullptr);           // exact tokens only
    assert(store.find("bob", {1, 2, 3}) == nullptr);          // another key never matches
    assert(!store.put(snap("big", {1}, 2000)));                // larger than the cap: refused, nothing evicted
    assert(store.entries() == 1);
    assert(store.put(snap("b", {4, 5}, 300)) && store.put(snap("c", {6}, 300)));
    assert(store.find("alice", {1, 2, 3}) != nullptr);        // touch: alice becomes the most recent
    assert(store.put(snap("d", {7}, 300)));                    // over the cap: least recent (b) leaves
    assert(store.find("b", {4, 5}) == nullptr && store.find("alice", {1, 2, 3}) != nullptr);
    assert(store.bytes() <= 1000);
    assert(store.put(snap("alice", {1, 2, 3}, 100)));          // same key and tokens replace, never duplicate
    assert(store.find("alice", {1, 2, 3})->state.size() == 100);
    store.clear();
    assert(store.bytes() == 0 && store.entries() == 0);
}

// Reads [path] and returns the issue; [detail] receives the reason of an invalid file.
static PrefixFileIssue read_with(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                 std::vector<uint8_t> &state, std::string &detail) {
    detail.clear();
    return read_prefix_file(path, key, tokens, state, detail);
}

static void file_checks(const std::string &dir) {
    const auto snapshot = snap("owner|1|128|256|256", {3, 1, 4, 1, 5, 9, 2, 6}, 500, 9);
    const auto path = prefix_file_path(dir, "abc123", snapshot.key, snapshot.tokens);
    assert(path.find("abc123-") != std::string::npos && path.find("owner") == std::string::npos); // hashed name
    assert(write_prefix_file(path, snapshot));
    std::vector<uint8_t> state;
    std::string detail;
    assert(read_with(path, snapshot.key, snapshot.tokens, state, detail) == PrefixFileIssue::None && state == snapshot.state);
    assert(detail.empty() && !fs::exists(path + ".tmp"));

    assert(write_prefix_file(path, snapshot));                 // rewrite is atomic and keeps one file
    assert(read_with(path, "other-owner|1|128|256|256", snapshot.tokens, state, detail) == PrefixFileIssue::Invalid);
    assert(detail == "key length differs; file removed" && !fs::exists(path)); // key of another length: discarded with its reason

    assert(write_prefix_file(path, snapshot));
    assert(read_with(path, "OWNER|1|128|256|256", snapshot.tokens, state, detail) == PrefixFileIssue::Invalid);
    assert(detail == "key differs; file removed" && !fs::exists(path)); // same length, other owner

    assert(write_prefix_file(path, snapshot));
    assert(read_with(path, snapshot.key, {3, 1, 4}, state, detail) == PrefixFileIssue::Invalid);
    assert(detail == "token count differs; file removed" && !fs::exists(path)); // token mismatch: discarded

    assert(write_prefix_file(path, snapshot));
    fs::resize_file(path, fs::file_size(path) - 10);            // truncated write: size check fails
    assert(read_with(path, snapshot.key, snapshot.tokens, state, detail) == PrefixFileIssue::Invalid);
    assert(detail == "state size differs from the file; file removed" && !fs::exists(path));

    std::ofstream(path, std::ios::binary) << "not a snapshot";
    assert(read_with(path, snapshot.key, snapshot.tokens, state, detail) == PrefixFileIssue::Invalid);
    assert(detail == "bad magic; file removed" && !fs::exists(path)); // bad magic
    assert(read_with(path, snapshot.key, snapshot.tokens, state, detail) == PrefixFileIssue::Absent && detail.empty()); // missing: plain miss
}

// A mapped read validates like read_prefix_file, exposes the state without a copy and refreshes the file's modification time (LRU).
static void map_checks(const std::string &dir) {
    const auto snapshot = snap("mapkey", {5, 6, 7}, 4096, 3);
    const auto path = prefix_file_path(dir, "c3", snapshot.key, snapshot.tokens);
    assert(write_prefix_file_with(path, snapshot.key, snapshot.tokens, snapshot.state.size(), [&](uint8_t *out) {
        for (size_t i = 0; i < snapshot.state.size(); ++i) out[i] = snapshot.state[i];  // filled in place, no vector
        return true;
    }));
    assert(!fs::exists(path + ".tmp") && fs::file_size(path) == prefix_map::header_size(snapshot.key, 3) + 4096);
    fs::last_write_time(path, fs::file_time_type::clock::now() - std::chrono::hours(5));
    const auto before = fs::last_write_time(path);
    MappedPrefixState mapped;
    std::string detail;
    assert(map_prefix_file(path, snapshot.key, snapshot.tokens, mapped, detail) == PrefixFileIssue::None);
    assert(mapped.size == 4096 && mapped.state[0] == 3 && mapped.state[4095] == 3);
    assert(fs::last_write_time(path) > before + std::chrono::hours(4)); // LRU: a hit makes the file the newest
    mapped.file.release();
    assert(!write_prefix_file_with(path + "x", "k", {1}, 0, [](uint8_t *) { return true; }) && !fs::exists(path + "x")); // empty state refused
    assert(!write_prefix_file_with(path + "y", "k", {1}, 8, [](uint8_t *) { return false; }) && !fs::exists(path + "y")); // failed fill leaves nothing
    assert(!fs::exists(path + "y.tmp") && !fs::exists(path + "x.tmp"));
    MappedPrefixState wrong;
    assert(map_prefix_file(path, "mapkez", snapshot.tokens, wrong, detail) == PrefixFileIssue::Invalid && !fs::exists(path));
    assert(map_prefix_file(path, "mapkey", snapshot.tokens, wrong, detail) == PrefixFileIssue::Absent);
}

static void prune_checks(const std::string &dir) {
    const auto old_path = prefix_file_path(dir, "a1", "k", {1});
    const auto mid_path = prefix_file_path(dir, "a1", "k", {2});
    const auto new_path = prefix_file_path(dir, "b2", "k", {3});
    assert(write_prefix_file(old_path, snap("k", {1}, 400)) && write_prefix_file(mid_path, snap("k", {2}, 400)) &&
           write_prefix_file(new_path, snap("k", {3}, 400)));
    fs::last_write_time(old_path, fs::file_time_type::clock::now() - std::chrono::hours(3));
    fs::last_write_time(mid_path, fs::file_time_type::clock::now() - std::chrono::hours(2));
    std::ofstream(old_path + ".tmp") << "leftover";
    const auto foreign = dir + "/summary.signature.tmp"; // Kotlin's own temporary files share the directory
    const auto odd_tag = dir + "/xyz-0123456789abcdef.nlpc.tmp";
    std::ofstream(foreign) << "keep"; std::ofstream(odd_tag) << "keep";
    prune_prefix_files(dir, 900, new_path);                     // three files of ~400 bytes: the oldest goes
    assert(!fs::exists(old_path) && fs::exists(mid_path) && fs::exists(new_path) && !fs::exists(old_path + ".tmp"));
    assert(fs::exists(foreign) && fs::exists(odd_tag));          // only <hex tag>-<16 hex>.nlpc.tmp is pruned
    fs::remove(foreign); fs::remove(odd_tag);
    prune_prefix_files(dir, 0, mid_path);                       // limit zero still keeps the file being written
    assert(!fs::exists(new_path) && fs::exists(mid_path));
    assert(write_prefix_file(new_path, snap("k", {3}, 400)));
    assert(remove_prefix_files_of(dir, "a1") == 1 && !fs::exists(mid_path) && fs::exists(new_path)); // other tags stay
}

// The save line is the only evidence of snapshot size and of a refused RAM copy on device: its text is part of the contract.
static void save_line_checks() {
    assert(prefix_save_line(1343, 36700000, true, true, kPrefixMemoryBytes) ==
           "Prefix snapshot saved: tokens=1343 bytes=36700000 ram=stored disk=stored ram_cap=100663296");
    assert(prefix_save_line(1343, 120000000, false, false, kPrefixMemoryBytes) ==
           "Prefix snapshot saved: tokens=1343 bytes=120000000 ram=refused disk=none ram_cap=100663296");
}

static void mapped_line_check() {
    assert(prefix_save_line_mapped(1343, 36700000) == "Prefix snapshot saved: tokens=1343 bytes=36700000 disk=mapped ram=page-cache");
}

int main(int argc, char **argv) {
    store_checks();
    save_line_checks();
    mapped_line_check();
    const std::string dir = argc > 1 ? argv[1] : "build/native-tests/prefix-snapshot-files";
    fs::remove_all(dir);
    fs::create_directories(dir);
    file_checks(dir);
    map_checks(dir);
    prune_checks(dir);
    fs::remove_all(dir);
    std::puts("Prefix snapshot checks passed: save log line, RAM cap and LRU, exact matching, disk validation, pruning, removal by model");
}

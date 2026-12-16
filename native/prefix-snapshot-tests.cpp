// Host checks for the RAM store and the disk format of prefix snapshots (no llama): cap, LRU, exact matching,
// validation on read, pruning and removal by model tag. Run by tools/check.sh.
#include "prefix-snapshot.hpp"
#include "prefix-restore.hpp"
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

// The longest saved copy whose exact tokens start the prompt: RAM and disk, owner isolated, above the reused tokens only.
static void longest_prefix_checks(const std::string &dir) {
    PrefixSnapshotStore store(10000);
    assert(store.put(snap("alice", {1, 2, 3}, 100)) && store.put(snap("alice", {1, 2, 3, 4, 5}, 100)) && store.put(snap("alice", {9, 9}, 100)));
    assert(store.put(snap("bob", {1, 2, 3, 4}, 100)));
    const auto *hit = store.find_longest_prefix("alice", {1, 2, 3, 4, 5, 6}, 0);
    assert(hit && hit->tokens == (std::vector<int32_t>{1, 2, 3, 4, 5}));   // the longest copy that starts the prompt
    assert(store.find_longest_prefix("alice", {1, 2, 3, 4}, 0)->tokens.size() == 3); // a shorter prompt keeps the shorter copy
    assert(store.find_longest_prefix("alice", {1, 2, 3, 4, 5, 6}, 5) == nullptr);   // not longer than the reused tokens
    assert(store.find_longest_prefix("alice", {1, 2}, 0) == nullptr);                // a copy longer than the prompt never matches
    assert(store.find_longest_prefix("alice", {1, 2, 4, 5}, 0) == nullptr);          // tokens must be exact, not a shared fragment
    assert(store.find_longest_prefix("bob", {1, 2, 3, 4, 5}, 0)->tokens.size() == 4); // another owner's copy is never used
    assert(store.find_longest_prefix("carol", {1, 2, 3}, 0) == nullptr);

    // Disk: headers name the owner and the tokens; another model's tag is never read.
    const std::string key = "alice|1|128|256|256";
    assert(write_prefix_file(prefix_file_path(dir, "m1", key, {1, 2, 3}), snap(key, {1, 2, 3}, 300)));
    assert(write_prefix_file(prefix_file_path(dir, "m1", key, {1, 2, 3, 4, 5}), snap(key, {1, 2, 3, 4, 5}, 300)));
    assert(write_prefix_file(prefix_file_path(dir, "m1", key, {7}), snap(key, {7}, 300)));
    assert(write_prefix_file(prefix_file_path(dir, "m2", key, {1, 2, 3, 4, 5}), snap(key, {1, 2, 3, 4, 5}, 300)));
    assert(write_prefix_file(prefix_file_path(dir, "m1", "bob|1|128|256|256", {1, 2, 3, 4, 5}), snap("bob|1|128|256|256", {1, 2, 3, 4, 5}, 300)));
    const auto found = find_prefix_files(dir, "m1", key, {1, 2, 3, 4, 5, 6}, 0);
    assert(found.size() == 2 && found[0].tokens == 5 && found[1].tokens == 3); // longest first, other tags and owners excluded
    assert(find_prefix_files(dir, "m1", key, {1, 2, 3, 4, 5, 6}, 3).size() == 1);  // only copies above the reused tokens
    assert(find_prefix_files(dir, "m1", key, {1, 2, 3, 4}, 0).size() == 1);         // a shorter prompt keeps only the copy it starts
    assert(find_prefix_files(dir, "m1", "other|1|128|256|256", {1, 2, 3}, 0).empty());
    assert(find_prefix_files("", "m1", key, {1, 2, 3}, 0).empty());
    std::puts("  longest saved prefix: RAM and disk copies, exact tokens, owner and model isolation");
}

// The restore order: the longest copy first, a tie to RAM, a failed copy empties the context (reused drops to 0).
static void longest_first_checks() {
    std::vector<std::string> log;
    const auto ram_ok = [&] { log.push_back("ram"); return RestoreStep::Restored; };
    const auto disk_ok = [&](size_t index) { log.push_back("disk" + std::to_string(index)); return RestoreStep::Restored; };
    auto hit = restore_longest_first(0, 1024, {2048, 1024}, ram_ok, disk_ok);
    assert(hit.source == PrefixSource::Disk && hit.reused == 2048 && log == (std::vector<std::string>{"disk0"}));
    log.clear();
    hit = restore_longest_first(0, 1024, {1024}, ram_ok, disk_ok);
    assert(hit.source == PrefixSource::Memory && hit.reused == 1024 && log == (std::vector<std::string>{"ram"})); // tie goes to RAM
    log.clear();
    const auto ram_missing_disk_hit = [&] { log.push_back("ram"); return RestoreStep::Failed; };
    hit = restore_longest_first(16, 40, {30}, ram_missing_disk_hit, disk_ok);
    assert(hit.source == PrefixSource::Disk && hit.reused == 30 && log == (std::vector<std::string>{"ram", "disk0"})); // failed RAM, then disk
    log.clear();
    const auto disk_missing = [&](size_t) { log.push_back("disk"); return RestoreStep::Missing; };
    hit = restore_longest_first(16, 0, {30, 20}, ram_ok, disk_missing);
    assert(hit.source == PrefixSource::None && hit.reused == 16 && log.size() == 2); // a miss keeps the reused tokens
    log.clear();
    const auto disk_failed = [&](size_t) { log.push_back("disk"); return RestoreStep::Failed; };
    hit = restore_longest_first(16, 0, {30, 20}, ram_ok, disk_failed);
    assert(hit.source == PrefixSource::None && hit.reused == 0 && log.size() == 2); // a failed copy empties the context
    log.clear();
    hit = restore_longest_first(16, 16, {}, ram_ok, disk_ok);
    assert(hit.source == PrefixSource::None && hit.reused == 16 && log.empty()); // nothing longer than the reused tokens
    std::puts("  longest-first restore order: RAM tie, disk fallback, failed copy empties, miss keeps reuse");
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

// Exact-state models cannot shorten a saved state, so each distinct stable boundary is one full file (95-106 MB for a 4B model
// on device). Four such files, as one chat's tool and skill variants produce, must all fit when the volume has room: a fixed
// 256 MiB budget evicted the oldest one (the phone log shows the 1300-token copy removed by the save of the 529-token copy).
// With little free space the budget falls to its floor and the oldest copies go, never the one just written.
static void disk_budget_checks(const std::string &parent) {
    const std::string dir = parent + "/budget"; // own directory: the other checks' files would count toward the total
    fs::create_directories(dir);
    const uint64_t sizes[] = {95321364, 105749220, 70038732, 105814804}; // bytes of the phone's saved snapshots
    uint64_t total = 0;
    std::vector<std::string> paths;
    for (size_t index = 0; index < 4; ++index) {
        const auto path = prefix_file_path(dir, "d1", "k", {static_cast<int32_t>(index)});
        std::ofstream(path) << "sparse"; // sparse: the prune only reads the size, so the test writes no real megabytes
        fs::resize_file(path, sizes[index]);
        fs::last_write_time(path, fs::file_time_type::clock::now() - std::chrono::minutes(10 - static_cast<int>(index)));
        paths.push_back(path);
        total += sizes[index];
    }
    assert(total > kPrefixDiskMinBytes);                       // the scenario overflows the floor
    assert(prefix_files_bytes(dir) == total);
    const uint64_t roomy = prefix_disk_budget(uint64_t{64} << 30, total);
    assert(roomy == kPrefixDiskMaxBytes);
    prune_prefix_files(dir, roomy, paths.back());
    for (const auto &path : paths) assert(fs::exists(path));   // plenty of space: all four copies stay
    std::vector<std::string> evicted;
    const uint64_t tight = prefix_disk_budget(uint64_t{64} << 20, total);
    assert(tight == kPrefixDiskMinBytes);
    prune_prefix_files(dir, tight, paths.back(), [&](const std::string &file, uint64_t bytes, uint64_t) {
        evicted.push_back(file);
        assert(bytes == sizes[evicted.size() - 1]);
    });
    assert(evicted.size() == 2 && !fs::exists(paths[0]) && !fs::exists(paths[1])); // oldest two: 281 MB still over 256 MiB
    assert(fs::exists(paths[2]) && fs::exists(paths[3]));
    assert(prefix_files_bytes(dir) == sizes[2] + sizes[3]);
    assert(free_bytes_of_volume(dir) > 0);
    assert(remove_prefix_files_of(dir, "d1") == 2);
    fs::remove_all(dir);
}

// The budget is a pure function of free space and cache use: a table covers the floor, the ceiling, the share and odd inputs.
static void disk_budget_table_checks() {
    const uint64_t MiB = uint64_t{1} << 20, GiB = uint64_t{1} << 30;
    struct Row { uint64_t free_bytes, cache_bytes, expected; };
    const Row rows[] = {
        {0, 0, kPrefixDiskMinBytes},                 // nothing free, empty cache: the floor
        {1 * MiB, 0, kPrefixDiskMinBytes},           // low free space: the floor
        {2 * GiB, 0, kPrefixDiskMinBytes},          // 2 GiB / 8 = 256 MiB exactly
        {4 * GiB, 0, 512 * MiB},                     // one eighth of the free space
        {8 * GiB, 0, kPrefixDiskMaxBytes},           // 1 GiB exactly: the ceiling
        {100 * GiB, 0, kPrefixDiskMaxBytes},         // plenty: the ceiling
        {0, 4 * GiB, 512 * MiB},                     // no free space, but the cache already uses 4 GiB: that space counts
        {0, 512 * MiB, kPrefixDiskMinBytes},         // the cache alone is small: the floor
        {1 * GiB, 1 * GiB, kPrefixDiskMinBytes},     // 2 GiB available / 8 = 256 MiB
        {3 * GiB, 1 * GiB, 512 * MiB},               // 4 GiB available / 8
        {UINT64_MAX, 0, kPrefixDiskMaxBytes},        // odd input: no overflow, the ceiling
        {UINT64_MAX, UINT64_MAX, kPrefixDiskMaxBytes},
        {0, UINT64_MAX, kPrefixDiskMaxBytes},
    };
    for (const auto &row : rows) assert(prefix_disk_budget(row.free_bytes, row.cache_bytes) == row.expected);
    assert(kPrefixDiskMinBytes == 256 * MiB && kPrefixDiskMaxBytes == GiB);
}

// The save line is the only evidence of snapshot size and of a refused RAM copy on device: its text is part of the contract.
static void save_line_checks() {
    assert(prefix_save_line(1343, 36700000, true, true, kPrefixMemoryBytes) ==
           "Prefix snapshot saved: tokens=1343 bytes=36700000 ram=stored disk=stored ram_cap=100663296");
    assert(prefix_save_line(1343, 120000000, false, false, kPrefixMemoryBytes) ==
           "Prefix snapshot saved: tokens=1343 bytes=120000000 ram=refused disk=none ram_cap=100663296");
}

static void evict_line_check() {
    assert(prefix_evict_line("abc123-0123456789abcdef.nlpc", 95321364, 268435456, 175853536) ==
           "Prefix snapshot evicted: tokens=abc123-0123456789abcdef.nlpc, bytes=95321364, budget=268435456, used=175853536");
}

static void mapped_line_check() {
    assert(prefix_save_line_mapped(1343, 36700000, 268435456, 175853536) ==
           "Prefix snapshot saved: tokens=1343 bytes=36700000 disk=mapped ram=page-cache budget=268435456 used=175853536");
    assert(prefix_save_line_mapped(32, 0, UINT64_MAX, 0) ==
           "Prefix snapshot saved: tokens=32 bytes=0 disk=mapped ram=page-cache budget=18446744073709551615 used=0");
}

int main(int argc, char **argv) {
    store_checks();
    save_line_checks();
    evict_line_check();
    mapped_line_check();
    const std::string dir = argc > 1 ? argv[1] : "build/native-tests/prefix-snapshot-files";
    fs::remove_all(dir);
    fs::create_directories(dir);
    file_checks(dir);
    map_checks(dir);
    prune_checks(dir);
    disk_budget_table_checks();
    disk_budget_checks(dir);
    longest_prefix_checks(dir);
    longest_first_checks();
    fs::remove_all(dir);
    std::puts("Prefix snapshot checks passed: save and eviction log lines, RAM cap and LRU, exact matching, disk validation, dynamic disk budget, pruning, removal by model");
}

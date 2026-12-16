// Host checks for the failure paths of prefix snapshots (no llama): a transient open failure keeps a valid file, an empty or
// unmappable entry is handled without deleting real data, a full device fails the zero fill instead of a later mapped write,
// and the RAM store answers the cap before a copy is made. Run by tools/check-native.sh.
#include "prefix-snapshot.hpp"
#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-write.hpp"
#include <fcntl.h>
#include <sys/resource.h>
#include <unistd.h>
#include <algorithm>
#include <cassert>
#include <cerrno>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iterator>

namespace fs = std::filesystem;

static PrefixSnapshot snap(const std::string &key, std::vector<int32_t> tokens, size_t state_bytes, uint8_t fill = 0) {
    return PrefixSnapshot{key, std::move(tokens), std::vector<uint8_t>(state_bytes, fill)};
}

// EMFILE on open (descriptor limit reached) is a miss that keeps the snapshot: it is valid and the next read maps it.
static void transient_open_keeps_file(const std::string &dir) {
    const auto snapshot = snap("k", {1, 2, 3}, 2048, 5);
    const auto path = prefix_file_path(dir, "t1", snapshot.key, snapshot.tokens);
    assert(write_prefix_file(path, snapshot));
    rlimit saved{};
    assert(getrlimit(RLIMIT_NOFILE, &saved) == 0);
    rlimit low = saved;
    low.rlim_cur = 3; // stdin, stdout and stderr stay open; the next open needs descriptor 3 and fails with EMFILE
    assert(setrlimit(RLIMIT_NOFILE, &low) == 0);
    MappedPrefixState mapped;
    std::string detail;
    const PrefixFileIssue issue = map_prefix_file(path, snapshot.key, snapshot.tokens, mapped, detail);
    assert(setrlimit(RLIMIT_NOFILE, &saved) == 0);
    assert(issue == PrefixFileIssue::Unreadable && fs::exists(path) && !mapped.state);
    std::vector<uint8_t> state;
    assert(read_prefix_file(path, snapshot.key, snapshot.tokens, state, detail) == PrefixFileIssue::None && state == snapshot.state);
    fs::remove(path);
}

// An entry that is not a regular file (a directory) is not a snapshot: it is reported and never deleted, even when it is empty.
static void unmappable_entry_is_kept(const std::string &dir) {
    const auto path = prefix_file_path(dir, "t2", "k", {9});
    fs::create_directory(path);
    MappedPrefixState mapped;
    std::string detail;
    assert(map_prefix_file(path, "k", {9}, mapped, detail) == PrefixFileIssue::Unreadable && fs::is_directory(path));
    fs::remove(path);
}

// A zero-byte file is truncated, not a valid snapshot: it is removed as invalid.
static void empty_file_is_removed(const std::string &dir) {
    const auto path = prefix_file_path(dir, "t3", "k", {4});
    std::ofstream(path, std::ios::binary).close();
    MappedPrefixState mapped;
    std::string detail;
    assert(map_prefix_file(path, "k", {4}, mapped, detail) == PrefixFileIssue::Invalid && !fs::exists(path));
    assert(detail == "empty file; file removed");
}

static int allocate_unsupported_calls = 0;
static int allocate_unsupported(int, off_t) { ++allocate_unsupported_calls; return EOPNOTSUPP; }
static int allocate_io_error(int, off_t) { return EIO; }

// Without preallocation the file is filled with zeros, so every byte is backed before the mapping is written.
static void zero_fill_checks(const std::string &dir) {
    const std::string path = dir + "/zero-fill.bin";
    const size_t total = (size_t{150} << 10) + 17; // crosses the 64 KiB fill chunk
    int fd = ::open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    assert(fd >= 0);
    const bool reserved = prefix_map::reserve_blocks(fd, total, allocate_unsupported);
    ::close(fd);
    assert(reserved && allocate_unsupported_calls == 1 && fs::file_size(path) == total);
    std::ifstream in(path, std::ios::binary);
    const std::vector<char> bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    assert(bytes.size() == total && std::all_of(bytes.begin(), bytes.end(), [](char c) { return c == 0; }));

    // A real allocation error is not an unsupported filesystem: no fill is attempted and the error is reported.
    const std::string other = dir + "/io-error.bin";
    fd = ::open(other.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    assert(fd >= 0);
    const bool failed = prefix_map::reserve_blocks(fd, total, allocate_io_error);
    ::close(fd);
    assert(!failed && fs::file_size(other) == 0);

    // A full device: the zero fill gets ENOSPC (/dev/full always reports it), so the write fails before any mapping.
    const int full = ::open("/dev/full", O_WRONLY | O_CLOEXEC);
    if (full < 0) {
        std::puts("SKIP: /dev/full not available, ENOSPC path not exercised");
    } else {
        const bool full_ok = prefix_map::reserve_blocks(full, 4096, allocate_unsupported);
        ::close(full);
        assert(!full_ok);
    }
    // The default allocator path still produces a mapped file of the requested size.
    const std::string mapped_path = dir + "/mapped.bin";
    assert(prefix_map::write_mapped(mapped_path, 4096, [](uint8_t *base) { base[0] = 7; base[4095] = 9; return true; }));
    assert(fs::file_size(mapped_path) == 4096);
    fs::remove(mapped_path);
    fs::remove(path);
    fs::remove(other);
}

// The RAM store answers whether a copy of these sizes would be kept, and agrees with put at the exact cap.
static void ram_fit_checks() {
    PrefixSnapshotStore store(1000);
    const size_t exact = 1000 - 3 * sizeof(int32_t) - 1; // state bytes that fill the cap with 3 tokens and a 1-byte key
    assert(store.fits(exact, 3, 1) && !store.fits(exact + 1, 3, 1));
    assert(!store.fits(120000000, 1343, 40)); // the case from the save log: refused without a copy
    assert(!store.put(snap("k", {1, 2, 3}, exact + 1)) && store.entries() == 0);
    assert(store.put(snap("k", {1, 2, 3}, exact)) && store.bytes() == 1000);
}

int main(int argc, char **argv) {
    const std::string dir = argc > 1 ? argv[1] : "build/native-tests/prefix-snapshot-safety";
    std::filesystem::remove_all(dir);
    fs::create_directories(dir);
    transient_open_keeps_file(dir);
    unmappable_entry_is_kept(dir);
    empty_file_is_removed(dir);
    zero_fill_checks(dir);
    ram_fit_checks();
    fs::remove_all(dir);
    std::puts("Prefix snapshot safety checks passed: transient open kept, unmappable kept, empty removed, zero fill on full device, RAM fit");
}

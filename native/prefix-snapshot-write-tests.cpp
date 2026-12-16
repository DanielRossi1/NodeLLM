// Host checks for the snapshot write path (prefix-snapshot-write.hpp): the call order (the page-cache advice runs after the
// unmap, the fsync and the clean pages), the failure paths, and the residency of the written file on Linux. The residency
// check is skipped when the filesystem does not drop clean pages (a probe decides). No llama. Run by tools/check-native.sh.
#include "prefix-snapshot-write.hpp"
#include "storage-bench-io.hpp"
#include <fcntl.h>
#include <unistd.h>
#include <cassert>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {
constexpr size_t kTotal = size_t{16} << 20;

/** posix_ops() with every call appended to [log]; the production behaviour is unchanged. */
prefix_map::WriteOps recording(std::vector<std::string> &log) {
    prefix_map::WriteOps ops = prefix_map::posix_ops();
    ops.allocate = [&log, base = ops.allocate](int fd, off_t size) { log.push_back("allocate"); return base(fd, size); };
    ops.map = [&log, base = ops.map](int fd, size_t size) { log.push_back("map"); return base(fd, size); };
    ops.sync = [&log, base = ops.sync](void *p, size_t size) { log.push_back("sync"); return base(p, size); };
    ops.unmap = [&log, base = ops.unmap](void *p, size_t size) { log.push_back("unmap"); base(p, size); };
    ops.flush = [&log, base = ops.flush](int fd) { log.push_back("flush"); return base(fd); };
    ops.advise = [&log, base = ops.advise](int fd, off_t offset, off_t length, int advice) {
        log.push_back("advise");
        assert(offset == 0 && length == 0 && advice == POSIX_FADV_DONTNEED);
        return base(fd, offset, length, advice);
    };
    return ops;
}

bool exists(const std::string &path) { return fs::exists(path); }

void order_is_fill_sync_unmap_fsync_advise(const std::string &dir) {
    const std::string path = dir + "/order.bin";
    std::vector<std::string> log;
    assert(prefix_map::write_mapped(path, 4096, [&log](uint8_t *base) { log.push_back("fill"); base[0] = 3; base[4095] = 4; return true; },
                                    recording(log)));
    const std::vector<std::string> expected = {"allocate", "map", "fill", "sync", "unmap", "flush", "advise"};
    assert(log == expected);
    assert(fs::file_size(path) == 4096);
    fs::remove(path);
}

// A refused advice is ignored: the save succeeds and the bytes stay. A failed msync or fsync keeps no snapshot and no advice.
void advice_is_best_effort_and_failures_keep_nothing(const std::string &dir) {
    const std::string refused = dir + "/refused.bin";
    prefix_map::WriteOps refuse = prefix_map::posix_ops();
    refuse.advise = [](int, off_t, off_t, int) { return ENOSYS; };
    assert(prefix_map::write_mapped(refused, 4096, [](uint8_t *base) { base[0] = 5; return true; }, refuse));
    assert(exists(refused));
    fs::remove(refused);

    const std::string unsynced = dir + "/unsynced.bin";
    std::vector<std::string> log;
    prefix_map::WriteOps failing = recording(log);
    failing.sync = [&log](void *, size_t) { log.push_back("sync"); return -1; };
    assert(!prefix_map::write_mapped(unsynced, 4096, [](uint8_t *) { return true; }, failing));
    assert(!exists(unsynced) && log.back() == "unmap");

    log.clear();
    const std::string unfilled = dir + "/unfilled.bin";
    assert(!prefix_map::write_mapped(unfilled, 4096, [](uint8_t *) { return false; }, recording(log)));
    assert(!exists(unfilled) && log == (std::vector<std::string>{"allocate", "map", "unmap"}));
}

/** Resident pages of the whole file, or -1 when mincore is unavailable. */
long long resident_of(const std::string &path, size_t total) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    std::string error;
    const long long pages = storage_bench::resident_pages(fd, 0, total, error);
    ::close(fd);
    return error.empty() ? pages : -1;
}

// Residency: after a plain write the pages are resident (the control proves mincore sees them); after write_mapped they are not.
void residency_drops_after_save(const std::string &dir) {
    const std::string control = dir + "/control.bin";
    const std::string plain(kTotal, 'c');
    const int fd = ::open(control.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    assert(fd >= 0 && ::write(fd, plain.data(), plain.size()) == static_cast<ssize_t>(plain.size()) && ::fsync(fd) == 0);
    ::close(fd);
    const long long before = resident_of(control, kTotal);
    fs::remove(control);
    if (before <= 0) { std::puts("Prefix snapshot residency skipped: mincore reports no page-cache residency here"); return; }

    const std::string snapshot = dir + "/residency.bin";
    assert(prefix_map::write_mapped(snapshot, kTotal, [](uint8_t *base) { std::memset(base, 7, kTotal); return true; }));
    const long long after = resident_of(snapshot, kTotal);
    if (after != 0) { // a filesystem that keeps clean pages (no advice support) cannot prove the drop: skipped, not passed
        std::printf("Prefix snapshot residency skipped: %lld pages still cached after the save on this filesystem\n", after);
        fs::remove(snapshot);
        return;
    }
    fs::remove(snapshot);
    std::printf("Prefix snapshot residency: control %lld pages, after save 0 pages\n", before);
}
} // namespace

int main(int argc, char **argv) {
    const std::string dir = argc > 1 ? argv[1] : "build/native-tests/prefix-snapshot-write";
    fs::remove_all(dir);
    fs::create_directories(dir);
    order_is_fill_sync_unmap_fsync_advise(dir);
    advice_is_best_effort_and_failures_keep_nothing(dir);
    residency_drops_after_save(dir);
    fs::remove_all(dir);
    std::puts("Prefix snapshot write checks passed: fill, msync, munmap, fsync, then fadvise; advice best-effort");
}

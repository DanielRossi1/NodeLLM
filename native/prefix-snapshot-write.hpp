#pragma once
// Writing a prefix snapshot file (docs/prompt-cache.md): blocks are reserved, the state is filled through a shared mapping,
// and once the written pages are clean they are dropped from the page cache. The system calls go through WriteOps so the
// order is testable; production uses posix_ops(). The drop is best-effort: a failing advice never fails a save.
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <algorithm>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace prefix_map {

/** The system calls of a snapshot write, in the order write_mapped issues them. 0 means success, except advise (error number). */
struct WriteOps {
    std::function<int(int fd, off_t size)> allocate;                              // posix_fallocate
    std::function<void *(int fd, size_t size)> map;                               // MAP_SHARED read-write, MAP_FAILED on error
    std::function<int(void *base, size_t size)> sync;                             // msync(MS_SYNC)
    std::function<void(void *base, size_t size)> unmap;                           // madvise(MADV_DONTNEED) then munmap
    std::function<int(int fd)> flush;                                             // fsync
    std::function<int(int fd, off_t offset, off_t length, int advice)> advise;    // posix_fadvise
};

inline WriteOps posix_ops() {
    return WriteOps{
        [](int fd, off_t size) { return posix_fallocate(fd, 0, size); },
        [](int fd, size_t size) { return mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0); },
        [](void *base, size_t size) { return msync(base, size, MS_SYNC); },
        [](void *base, size_t size) { madvise(base, size, MADV_DONTNEED); munmap(base, size); },
        [](int fd) { return fsync(fd); },
        [](int fd, off_t offset, off_t length, int advice) { return posix_fadvise(fd, offset, length, advice); },
    };
}

/** posix_fallocate reports a filesystem without preallocation as EOPNOTSUPP/EINVAL/ENOSYS; the zero fill below then takes over. */
inline bool unsupported(int error) { return error == EOPNOTSUPP || error == EINVAL || error == ENOSYS; }

/**
 * Makes [total] bytes of blocks available to [fd]. [allocate] is posix_fallocate (returns the error number). Without it, zeros
 * are written through the file: a sparse file would fail with SIGBUS inside the mapping when the disk fills, a write fails here.
 */
template <typename Allocate>
bool reserve_blocks(int fd, size_t total, Allocate allocate) {
    const int allocated = allocate(fd, static_cast<off_t>(total));
    if (allocated == 0) return true;
    if (!unsupported(allocated)) return false;
    constexpr size_t kChunk = size_t{64} << 10;
    const std::vector<uint8_t> zeros(kChunk, 0);
    for (size_t done = 0; done < total;) {
        const size_t count = std::min(kChunk, total - done);
        const ssize_t wrote = pwrite(fd, zeros.data(), count, static_cast<off_t>(done));
        if (wrote < 0 && errno == EINTR) continue;
        if (wrote <= 0) return false; // ENOSPC and other errors leave the file to be removed by the caller
        done += static_cast<size_t>(wrote);
    }
    return true;
}

/**
 * Creates [path] of [total] bytes and maps it shared for writing; [fill] receives the mapping. Order: fill, msync, munmap, fsync,
 * then posix_fadvise(DONTNEED) on the whole file. Advice is only effective on unmapped, clean pages, so it runs last; a refused
 * advice changes nothing because the snapshot is already on disk. Returns false on any other failure (file removed).
 */
template <typename Fill>
bool write_mapped(const std::string &path, size_t total, Fill fill, const WriteOps &ops = posix_ops()) {
    const int fd = ::open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return false;
    bool ok = reserve_blocks(fd, total, ops.allocate);
    void *base = ok ? ops.map(fd, total) : MAP_FAILED;
    if (base != MAP_FAILED) {
        ok = fill(static_cast<uint8_t *>(base)) && ops.sync(base, total) == 0;
        ops.unmap(base, total);
    } else ok = false;
    ok = ok && ops.flush(fd) == 0;
    if (ok) (void)ops.advise(fd, 0, 0, POSIX_FADV_DONTNEED);
    ok = ::close(fd) == 0 && ok;
    if (!ok) ::unlink(path.c_str());
    return ok;
}
} // namespace prefix_map

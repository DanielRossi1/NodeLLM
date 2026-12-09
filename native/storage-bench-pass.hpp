// Read pass of storage-bench: file opening, I/O mode resolution and the queue-depth reader pool.
#pragma once
#include "storage-bench-io.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <thread>

namespace storage_bench {
constexpr uint64_t kAlign = 4096;

struct Options {
    std::string path;
    size_t block = size_t{4} << 20;
    uint64_t total = uint64_t{1} << 30;
    int runs = 3;
    uint64_t start = 0;
    std::vector<int> depths{1};
    IoMode io = IoMode::Buffered;
};

struct Descriptor {
    int fd = -1;
    ~Descriptor() { if (fd >= 0) ::close(fd); }
};

/** Reads `want` bytes at `offset` into `buffer`; false on error or early end of file. */
bool read_full(int fd, void *buffer, size_t want, uint64_t offset) {
    size_t done = 0;
    while (done < want) {
        const ssize_t count = ::pread(fd, static_cast<char *>(buffer) + done, want - done, static_cast<off_t>(offset + done));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        done += static_cast<size_t>(count);
    }
    return true;
}

/** Opens the file; O_DIRECT only when `direct`. Returns -1 and sets `why` on failure. */
int open_file(const std::string &path, bool direct, std::string &why) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | (direct ? O_DIRECT : 0));
    if (fd < 0) why = std::string("open ") + (direct ? "O_DIRECT " : "") + path + ": " + std::strerror(errno);
    return fd;
}

/** Resolves --io: auto keeps O_DIRECT only when a probe read of the first block succeeds. */
IoMode resolve_io(const Options &o, std::string &note) {
    if (o.io == IoMode::Buffered) return o.io;
    std::string why;
    if (o.block % kAlign != 0 || o.start % kAlign != 0 || o.total % kAlign != 0) {
        why = "O_DIRECT needs block, start and total multiples of 4096";
        if (o.io == IoMode::Direct) throw std::invalid_argument(why);
        note = "auto fell back to buffered: " + why;
        return IoMode::Buffered;
    }
    Descriptor probe{open_file(o.path, true, why)};
    if (probe.fd >= 0) {
        void *raw = nullptr;
        if (posix_memalign(&raw, kAlign, o.block) == 0) {
            std::unique_ptr<void, void (*)(void *)> buffer(raw, std::free);
            if (read_full(probe.fd, buffer.get(), std::min<uint64_t>(o.block, o.total), o.start)) return IoMode::Direct;
            why = "probe read failed with O_DIRECT";
        }
    }
    if (o.io == IoMode::Direct) throw std::runtime_error("direct I/O unavailable: " + why);
    note = "auto fell back to buffered: " + why;
    return IoMode::Buffered;
}

/** One pass over [start, start + total): `depth` workers take blocks from a shared cursor. Returns elapsed seconds. */
double run_pass(int fd, const Options &o, int depth) {
    const uint64_t blocks = (o.total + o.block - 1) / o.block;
    std::atomic<uint64_t> cursor{0};
    std::atomic<bool> failed{false};
    std::mutex mutex;
    std::string error;
    auto worker = [&]() {
        void *raw = nullptr;
        if (posix_memalign(&raw, kAlign, o.block) != 0) { failed = true; return; }
        std::unique_ptr<void, void (*)(void *)> buffer(raw, std::free);
        for (uint64_t b = cursor.fetch_add(1); b < blocks && !failed; b = cursor.fetch_add(1)) {
            const uint64_t offset = b * o.block;
            const size_t want = static_cast<size_t>(std::min<uint64_t>(o.block, o.total - offset));
            if (!read_full(fd, buffer.get(), want, o.start + offset)) {
                std::lock_guard<std::mutex> lock(mutex);
                if (!failed.exchange(true)) error = "read failed or the file ends before the requested range";
                return;
            }
        }
    };
    const auto began = std::chrono::steady_clock::now();
    std::vector<std::thread> workers;
    for (int t = 0; t < depth; ++t) workers.emplace_back(worker);
    for (auto &w : workers) w.join();
    if (failed) throw std::runtime_error(error.empty() ? "posix_memalign failed" : error);
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - began).count();
}

} // namespace storage_bench

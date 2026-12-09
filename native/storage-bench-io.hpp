// Cache control and cold-read evidence for storage-bench: posix_fadvise with its return value checked,
// mincore residency of a read-only mapping, and /proc/self/io counters. Header-only, no llama dependency.
#pragma once
#include <sys/mman.h>
#include <unistd.h>

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <algorithm>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace storage_bench {

enum class IoMode { Buffered, Direct, Auto };

inline const char *io_mode_name(IoMode mode) {
    return mode == IoMode::Buffered ? "buffered" : mode == IoMode::Direct ? "direct" : "auto";
}

/** Parses --io. Throws std::invalid_argument on other values. */
inline IoMode parse_io_mode(const std::string &text) {
    if (text == "buffered") return IoMode::Buffered;
    if (text == "direct") return IoMode::Direct;
    if (text == "auto") return IoMode::Auto;
    throw std::invalid_argument("--io must be buffered, direct or auto");
}

/** Parses a comma list of queue depths, each 1..64 (for example "1,2,3,4"). */
inline std::vector<int> parse_depth_list(const std::string &text) {
    std::vector<int> depths;
    size_t from = 0;
    while (from <= text.size()) {
        const size_t comma = std::min(text.find(',', from), text.size());
        const std::string item = text.substr(from, comma - from);
        char *end = nullptr;
        const long depth = std::strtol(item.c_str(), &end, 10);
        if (item.empty() || *end != '\0' || depth < 1 || depth > 64) throw std::invalid_argument("--qd values must be 1..64");
        depths.push_back(static_cast<int>(depth));
        from = comma + 1;
    }
    return depths;
}

/** Drops cached pages of [offset, offset + length). Returns "" on success, else the strerror of the failure. */
inline std::string drop_cache(int fd, uint64_t offset, uint64_t length) {
    const int rc = ::posix_fadvise(fd, static_cast<off_t>(offset), static_cast<off_t>(length), POSIX_FADV_DONTNEED);
    return rc == 0 ? std::string() : std::string(std::strerror(rc));
}

/** Resident page-cache pages in [offset, offset + length), via mincore on a read-only mapping (mmap does not fault pages in). */
inline long long resident_pages(int fd, uint64_t offset, uint64_t length, std::string &error) {
    const long page = ::sysconf(_SC_PAGESIZE);
    if (length == 0 || offset % static_cast<uint64_t>(page) != 0) { error = "mincore needs a page-aligned, non-empty range"; return -1; }
    void *map = ::mmap(nullptr, length, PROT_READ, MAP_SHARED, fd, static_cast<off_t>(offset));
    if (map == MAP_FAILED) { error = std::string("mmap failed: ") + std::strerror(errno); return -1; }
    const size_t pages = (length + static_cast<uint64_t>(page) - 1) / static_cast<uint64_t>(page);
    std::vector<unsigned char> vec(pages);
    long long resident = -1;
    if (::mincore(map, length, vec.data()) == 0) {
        resident = 0;
        for (unsigned char v : vec) resident += (v & 1) ? 1 : 0;
    } else {
        error = std::string("mincore failed: ") + std::strerror(errno);
    }
    ::munmap(map, length);
    return resident;
}

/** One counter from /proc/self/io ("read_bytes" = bytes fetched from storage, "rchar" = bytes returned to callers). */
inline bool proc_io_counter(const char *key, uint64_t &value) {
    std::ifstream io("/proc/self/io");
    std::string line;
    const std::string prefix = std::string(key) + ":";
    while (std::getline(io, line)) {
        if (line.rfind(prefix, 0) == 0) {
            value = std::strtoull(line.c_str() + prefix.size(), nullptr, 10);
            return true;
        }
    }
    return false;
}

} // namespace storage_bench

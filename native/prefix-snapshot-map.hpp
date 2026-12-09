#pragma once
// Memory-mapped I/O of prefix snapshot files (docs/prompt-cache.md). Writing maps the file and lets the producer fill the state
// region in place; reading maps it read-only and hands out a pointer. No heap copy of the state in either direction, and the
// page cache is the reclaimable RAM tier. The header parser is shared by every reader so the format lives in one place.
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace prefix_map {
constexpr char kMagic[8] = {'N', 'L', 'P', 'C', 'v', '1', '\n', '\0'};
constexpr uint64_t kMaxState = uint64_t{1} << 32;

inline size_t header_size(const std::string &key, size_t tokens) {
    return sizeof(kMagic) + 4 + key.size() + 4 + tokens * sizeof(int32_t) + 8;
}

inline void write_header(uint8_t *out, const std::string &key, const std::vector<int32_t> &tokens, uint64_t state_size) {
    const uint32_t key_size = static_cast<uint32_t>(key.size()), count = static_cast<uint32_t>(tokens.size());
    std::memcpy(out, kMagic, sizeof(kMagic)); out += sizeof(kMagic);
    std::memcpy(out, &key_size, 4); out += 4;
    std::memcpy(out, key.data(), key.size()); out += key.size();
    std::memcpy(out, &count, 4); out += 4;
    std::memcpy(out, tokens.data(), tokens.size() * sizeof(int32_t)); out += tokens.size() * sizeof(int32_t);
    std::memcpy(out, &state_size, 8);
}

/** Null when the header matches; otherwise the first failed check. On success [body] is the state offset and [state_size] its length. */
inline const char *parse_header(const uint8_t *data, size_t size, const std::string &key, const std::vector<int32_t> &tokens,
                                size_t &body, uint64_t &state_size) {
    size_t at = 0;
    const auto take = [&](void *out, size_t count) { if (size - at < count) return false; std::memcpy(out, data + at, count); at += count; return true; };
    char magic[sizeof(kMagic)];
    uint32_t key_size = 0, count = 0;
    if (!take(magic, sizeof(magic)) || std::memcmp(magic, kMagic, sizeof(kMagic)) != 0) return "bad magic";
    if (!take(&key_size, 4) || key_size != key.size()) return "key length differs";
    if (size - at < key_size || std::memcmp(data + at, key.data(), key_size) != 0) return "key differs";
    at += key_size;
    if (!take(&count, 4) || count != tokens.size()) return "token count differs";
    if (size - at < count * sizeof(int32_t) || std::memcmp(data + at, tokens.data(), count * sizeof(int32_t)) != 0) return "tokens differ";
    at += count * sizeof(int32_t);
    if (!take(&state_size, 8)) return "header truncated";
    body = at;
    if (size - body != state_size) return "state size differs from the file";
    if (state_size == 0 || state_size >= kMaxState) return "state size out of range";
    return nullptr;
}

/** Read-only private mapping of a whole file; the pages are dropped from this process on destruction. */
class ReadMap {
public:
    ReadMap() = default;
    ReadMap(const ReadMap &) = delete; ReadMap &operator=(const ReadMap &) = delete;
    ReadMap(ReadMap &&other) noexcept : base_(other.base_), size_(other.size_) { other.base_ = nullptr; other.size_ = 0; }
    ~ReadMap() { release(); }
    /** False with errno-free reason in [absent] when the file does not exist; an empty or unmappable file is just not mapped. */
    bool open(const std::string &path, bool &absent) {
        release();
        const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        absent = fd < 0 && errno == ENOENT;
        if (fd < 0) return false;
        struct stat info {};
        if (fstat(fd, &info) == 0 && info.st_size > 0) {
            void *base = mmap(nullptr, static_cast<size_t>(info.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
            if (base != MAP_FAILED) { base_ = base; size_ = static_cast<size_t>(info.st_size); }
        }
        ::close(fd);
        return base_ != nullptr;
    }
    const uint8_t *data() const { return static_cast<const uint8_t *>(base_); }
    size_t size() const { return size_; }
    void release() { if (base_) { madvise(base_, size_, MADV_DONTNEED); munmap(base_, size_); base_ = nullptr; size_ = 0; } }
private:
    void *base_ = nullptr;
    size_t size_ = 0;
};

/** posix_fallocate reports a filesystem without preallocation as EOPNOTSUPP/EINVAL; a plain truncate then still sizes the file. */
inline bool unsupported(int error) { return error == EOPNOTSUPP || error == EINVAL || error == ENOSYS; }

/** Creates [path] of [total] bytes and maps it shared for writing; [fill] receives the mapping. Returns false on any failure (file removed). */
template <typename Fill>
bool write_mapped(const std::string &path, size_t total, Fill fill) {
    const int fd = ::open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return false;
    const int allocated = posix_fallocate(fd, 0, static_cast<off_t>(total)); // returns the error number, errno is not set
    bool ok = allocated == 0 || (unsupported(allocated) && ftruncate(fd, static_cast<off_t>(total)) == 0);
    void *base = ok ? mmap(nullptr, total, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0) : MAP_FAILED;
    if (base != MAP_FAILED) {
        ok = fill(static_cast<uint8_t *>(base)) && msync(base, total, MS_SYNC) == 0;
        madvise(base, total, MADV_DONTNEED);
        munmap(base, total);
    } else ok = false;
    ok = ok && fsync(fd) == 0;
    ok = ::close(fd) == 0 && ok;
    if (!ok) ::unlink(path.c_str());
    return ok;
}
} // namespace prefix_map

#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-map.hpp"
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <algorithm>
#include <cstdint>

namespace {
constexpr char kSuffix[] = ".nlpc";

// FNV-1a 64: a stable name for a key and its tokens; the stored key and tokens are compared on read.
uint64_t fnv1a(const std::string &text, uint64_t seed) {
    uint64_t hash = seed;
    for (const unsigned char byte : text) { hash ^= byte; hash *= 1099511628211ULL; }
    return hash;
}

/** True for "<tag 1-32 hex>-<16 hex>.nlpc.tmp", the temporary name write_prefix_file_with creates. */
bool is_snapshot_temporary(const std::string &name) {
    const std::string tail = std::string(kSuffix) + ".tmp";
    if (name.size() < tail.size() + 18 || name.compare(name.size() - tail.size(), tail.size(), tail) != 0) return false;
    const std::string stem = name.substr(0, name.size() - tail.size());
    const size_t dash = stem.size() - 17;
    if (stem[dash] != '-' || dash < 1 || dash > 32) return false;
    for (size_t at = 0; at < stem.size(); ++at) {
        const char c = stem[at];
        if (at != dash && !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
    }
    return true;
}

/** Marks [path] as just used for the disk LRU (prune sorts by modification time) without touching the access time. */
void touch_modified(const std::string &path) {
    const timespec times[2] = {{0, UTIME_OMIT}, {0, UTIME_NOW}};
    utimensat(AT_FDCWD, path.c_str(), times, AT_SYMLINK_NOFOLLOW);
}
} // namespace

std::string prefix_file_path(const std::string &directory, const std::string &model_tag, const std::string &key,
                             const std::vector<int32_t> &tokens) {
    const uint64_t hash = fnv1a(std::string(reinterpret_cast<const char *>(tokens.data()), tokens.size() * sizeof(int32_t)),
                                fnv1a(key, 14695981039346656037ULL));
    char name[40];
    std::snprintf(name, sizeof(name), "%016llx", static_cast<unsigned long long>(hash));
    return directory + "/" + model_tag + "-" + name + kSuffix;
}

bool write_prefix_file_with(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                            uint64_t state_size, const std::function<bool(uint8_t *)> &fill) {
    if (state_size == 0 || state_size >= prefix_map::kMaxState) return false;
    const std::string temporary = path + ".tmp";
    const size_t header = prefix_map::header_size(key, tokens.size());
    const bool written = prefix_map::write_mapped(temporary, header + state_size, [&](uint8_t *base) {
        prefix_map::write_header(base, key, tokens, state_size);
        return fill(base + header);
    });
    if (written && std::rename(temporary.c_str(), path.c_str()) == 0) return true;
    std::remove(temporary.c_str());
    return false;
}

bool write_prefix_file(const std::string &path, const PrefixSnapshot &snapshot) {
    return write_prefix_file_with(path, snapshot.key, snapshot.tokens, snapshot.state.size(), [&](uint8_t *out) {
        std::memcpy(out, snapshot.state.data(), snapshot.state.size());
        return true;
    });
}

PrefixFileIssue map_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                MappedPrefixState &mapped, std::string &detail) {
    bool absent = false;
    mapped.file.release();
    const bool opened = mapped.file.open(path, absent);
    if (absent) return PrefixFileIssue::Absent;
    size_t body = 0;
    uint64_t state_size = 0;
    const char *problem = opened ? prefix_map::parse_header(mapped.file.data(), mapped.file.size(), key, tokens, body, state_size) : "unreadable or empty file";
    if (!problem) {
        mapped.state = mapped.file.data() + body; mapped.size = static_cast<size_t>(state_size);
        touch_modified(path);
        return PrefixFileIssue::None;
    }
    mapped.file.release();
    std::remove(path.c_str());
    detail = std::string(problem) + "; file removed";
    return PrefixFileIssue::Invalid;
}

PrefixFileIssue read_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                 std::vector<uint8_t> &state, std::string &detail) {
    MappedPrefixState mapped;
    const PrefixFileIssue issue = map_prefix_file(path, key, tokens, mapped, detail);
    if (issue == PrefixFileIssue::None) state.assign(mapped.state, mapped.state + mapped.size);
    else state.clear();
    return issue;
}

namespace {
struct Candidate { std::string path; uint64_t size; int64_t modified; }; // modified: nanoseconds since the epoch

std::vector<Candidate> list_files(const std::string &directory, const std::string &suffix, bool &ok) {
    std::vector<Candidate> files;
    DIR *dir = opendir(directory.c_str());
    ok = dir != nullptr;
    if (!dir) return files;
    while (const dirent *entry = readdir(dir)) {
        const std::string name = entry->d_name;
        if (name.size() < suffix.size() || name.compare(name.size() - suffix.size(), suffix.size(), suffix) != 0) continue;
        struct stat info {};
        const std::string path = directory + "/" + name;
        if (stat(path.c_str(), &info) == 0) files.push_back({path, static_cast<uint64_t>(info.st_size),
                info.st_mtim.tv_sec * 1000000000LL + info.st_mtim.tv_nsec});
    }
    closedir(dir);
    return files;
}
} // namespace

void prune_prefix_files(const std::string &directory, uint64_t limit, const std::string &keep) {
    bool ok = false;
    // Only this module's own leftovers: the Kotlin side keeps other *.tmp files (signatures) in the same directory.
    for (const auto &temporary : list_files(directory, ".tmp", ok))
        if (is_snapshot_temporary(temporary.path.substr(temporary.path.find_last_of('/') + 1))) std::remove(temporary.path.c_str());
    auto files = list_files(directory, kSuffix, ok);
    uint64_t total = 0;
    for (const auto &file : files) total += file.size;
    std::sort(files.begin(), files.end(), [](const Candidate &a, const Candidate &b) { return a.modified < b.modified; });
    for (const auto &file : files) {
        if (total <= limit) break;
        if (file.path == keep) continue;
        if (std::remove(file.path.c_str()) == 0) total -= file.size;
    }
}

int remove_prefix_files_of(const std::string &directory, const std::string &model_tag) {
    bool ok = false;
    int removed = 0;
    for (const auto &file : list_files(directory, kSuffix, ok)) {
        const std::string name = file.path.substr(directory.size() + 1);
        if (name.compare(0, model_tag.size() + 1, model_tag + "-") == 0 && std::remove(file.path.c_str()) == 0) ++removed;
    }
    return removed;
}

#include "prefix-snapshot-file.hpp"
#include "prefix-snapshot-map.hpp"
#include "prefix-snapshot-write.hpp"
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <algorithm>
#include <filesystem>
#include <system_error>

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
    const auto invalid = [&](const char *problem) { // corrupt or foreign: deleted, so the next save replaces it
        std::remove(path.c_str()); detail = std::string(problem) + "; file removed"; return PrefixFileIssue::Invalid;
    };
    mapped.file.release();
    switch (mapped.file.open(path)) {
    case prefix_map::OpenStatus::Absent: return PrefixFileIssue::Absent;
    // Not corrupt: a transient failure (descriptor limit, I/O error) must not cost a valid snapshot, so the file stays.
    case prefix_map::OpenStatus::Unreadable: detail = "file could not be opened or mapped; kept"; return PrefixFileIssue::Unreadable;
    case prefix_map::OpenStatus::Empty: return invalid("empty file");
    case prefix_map::OpenStatus::Mapped: break;
    }
    size_t body = 0; uint64_t state_size = 0;
    if (const char *problem = prefix_map::parse_header(mapped.file.data(), mapped.file.size(), key, tokens, body, state_size)) {
        mapped.file.release();
        return invalid(problem);
    }
    mapped.state = mapped.file.data() + body; mapped.size = static_cast<size_t>(state_size);
    touch_modified(path);
    return PrefixFileIssue::None;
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

namespace {
/** True when the header at [path] holds [key] and exactly the first [length] of [tokens], with min_tokens < length <= tokens.size(). */
bool header_prefix_length(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens, size_t min_tokens, size_t &length) {
    FILE *file = std::fopen(path.c_str(), "rb");
    if (!file) return false;
    bool matches = false;
    char magic[sizeof(prefix_map::kMagic)];
    uint32_t key_size = 0, count = 0;
    if (std::fread(magic, 1, sizeof magic, file) == sizeof magic && std::memcmp(magic, prefix_map::kMagic, sizeof magic) == 0 &&
        std::fread(&key_size, 4, 1, file) == 1 && key_size == key.size()) {
        std::string stored(key_size, '\0');
        if (std::fread(stored.data(), 1, key_size, file) == key_size && stored == key &&
            std::fread(&count, 4, 1, file) == 1 && count > min_tokens && count <= tokens.size()) {
            std::vector<int32_t> head(count);
            if (std::fread(head.data(), sizeof(int32_t), count, file) == count &&
                std::memcmp(head.data(), tokens.data(), count * sizeof(int32_t)) == 0) {
                length = count;
                matches = true;
            }
        }
    }
    std::fclose(file);
    return matches;
}
} // namespace

std::vector<PrefixFileMatch> find_prefix_files(const std::string &directory, const std::string &model_tag, const std::string &key,
                                               const std::vector<int32_t> &tokens, size_t min_tokens) {
    std::vector<PrefixFileMatch> matches;
    if (directory.empty()) return matches;
    bool ok = false;
    for (const auto &file : list_files(directory, kSuffix, ok)) {
        const std::string name = file.path.substr(directory.size() + 1);
        if (name.compare(0, model_tag.size() + 1, model_tag + "-") != 0) continue; // another model's copies
        size_t length = 0;
        if (header_prefix_length(file.path, key, tokens, min_tokens, length)) matches.push_back({file.path, length});
    }
    std::sort(matches.begin(), matches.end(), [](const PrefixFileMatch &a, const PrefixFileMatch &b) { return a.tokens > b.tokens; });
    return matches;
}

uint64_t prefix_files_bytes(const std::string &directory) {
    bool ok = false;
    uint64_t total = 0;
    for (const auto &file : list_files(directory, kSuffix, ok)) total += file.size;
    return total;
}

uint64_t free_bytes_of_volume(const std::string &directory) {
    std::error_code error;
    const auto info = std::filesystem::space(directory, error);
    return error ? 0 : static_cast<uint64_t>(info.available);
}

void prune_prefix_files(const std::string &directory, uint64_t limit, const std::string &keep, const PrefixEvictionObserver &on_evict) {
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
        if (std::remove(file.path.c_str()) != 0) continue;
        total -= file.size;
        if (on_evict) on_evict(file.path.substr(file.path.find_last_of('/') + 1), file.size, total);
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

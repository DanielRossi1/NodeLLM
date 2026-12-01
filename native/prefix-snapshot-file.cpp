#include "prefix-snapshot-file.hpp"
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>
#include <algorithm>
#include <cstdint>

namespace {
constexpr char kMagic[8] = {'N', 'L', 'P', 'C', 'v', '1', '\n', '\0'};
constexpr char kSuffix[] = ".nlpc";

// FNV-1a 64: a stable name for a key and its tokens; the stored key and tokens are compared on read.
uint64_t fnv1a(const std::string &text, uint64_t seed) {
    uint64_t hash = seed;
    for (const unsigned char byte : text) { hash ^= byte; hash *= 1099511628211ULL; }
    return hash;
}

bool write_all(std::FILE *file, const void *data, size_t size) { return size == 0 || std::fwrite(data, 1, size, file) == size; }

bool read_all(std::FILE *file, void *data, size_t size) { return size == 0 || std::fread(data, 1, size, file) == size; }

/** Null when the header matches; otherwise the name of the first check that failed. */
const char *read_header(std::FILE *file, const std::string &key, const std::vector<int32_t> &tokens, uint64_t &state_size) {
    char magic[sizeof(kMagic)];
    uint32_t key_size = 0, count = 0;
    if (!read_all(file, magic, sizeof(magic)) || std::memcmp(magic, kMagic, sizeof(kMagic)) != 0) return "bad magic";
    if (!read_all(file, &key_size, sizeof(key_size)) || key_size != key.size()) return "key length differs";
    std::string stored(key_size, '\0');
    if (!read_all(file, stored.data(), key_size) || stored != key) return "key differs";
    if (!read_all(file, &count, sizeof(count)) || count != tokens.size()) return "token count differs";
    std::vector<int32_t> stored_tokens(count);
    if (!read_all(file, stored_tokens.data(), count * sizeof(int32_t)) || stored_tokens != tokens) return "tokens differ";
    return read_all(file, &state_size, sizeof(state_size)) ? nullptr : "header truncated";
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

bool write_prefix_file(const std::string &path, const PrefixSnapshot &snapshot) {
    const std::string temporary = path + ".tmp";
    std::FILE *file = std::fopen(temporary.c_str(), "wb");
    if (!file) return false;
    const uint32_t key_size = static_cast<uint32_t>(snapshot.key.size());
    const uint32_t count = static_cast<uint32_t>(snapshot.tokens.size());
    const uint64_t state_size = snapshot.state.size();
    bool ok = write_all(file, kMagic, sizeof(kMagic)) && write_all(file, &key_size, sizeof(key_size))
        && write_all(file, snapshot.key.data(), key_size) && write_all(file, &count, sizeof(count))
        && write_all(file, snapshot.tokens.data(), count * sizeof(int32_t)) && write_all(file, &state_size, sizeof(state_size))
        && write_all(file, snapshot.state.data(), snapshot.state.size());
    ok = std::fflush(file) == 0 && ok && fsync(fileno(file)) == 0;
    ok = std::fclose(file) == 0 && ok;
    if (ok && std::rename(temporary.c_str(), path.c_str()) == 0) return true;
    std::remove(temporary.c_str());
    return false;
}

PrefixFileIssue read_prefix_file(const std::string &path, const std::string &key, const std::vector<int32_t> &tokens,
                                 std::vector<uint8_t> &state, std::string &detail) {
    std::FILE *file = std::fopen(path.c_str(), "rb");
    if (!file) return PrefixFileIssue::Absent;
    uint64_t state_size = 0;
    const char *problem = read_header(file, key, tokens, state_size);
    if (!problem) {
        const long body = std::ftell(file);
        const bool sized = body >= 0 && std::fseek(file, 0, SEEK_END) == 0 && std::ftell(file) - body == static_cast<long>(state_size);
        if (!sized || std::fseek(file, body, SEEK_SET) != 0) problem = "state size differs from the file";
        else if (state_size == 0 || state_size >= (uint64_t{1} << 32)) problem = "state size out of range";
    }
    if (!problem) { state.resize(static_cast<size_t>(state_size)); if (!read_all(file, state.data(), state.size())) problem = "state truncated"; }
    std::fclose(file);
    if (!problem) return PrefixFileIssue::None;
    std::remove(path.c_str());
    state.clear(); detail = std::string(problem) + "; file removed";
    return PrefixFileIssue::Invalid;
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
    for (const auto &temporary : list_files(directory, ".tmp", ok)) std::remove(temporary.path.c_str());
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

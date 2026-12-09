#include "projector-file.hpp"
#include <cstdio>
#include <cstring>
#include <memory>
#include <sys/stat.h>

bool projector_file_usable(const std::string &path, std::string &reason, uint64_t &bytes) {
    struct stat info {};
    if (path.empty() || stat(path.c_str(), &info) != 0 || !S_ISREG(info.st_mode)) { reason = "Projector file not found."; return false; }
    bytes = static_cast<uint64_t>(info.st_size);
    std::unique_ptr<FILE, int (*)(FILE *)> file(fopen(path.c_str(), "rb"), fclose);
    if (!file) { reason = "Projector file cannot be read."; return false; }
    char magic[4] = {};
    if (fread(magic, 1, sizeof magic, file.get()) != sizeof magic || std::memcmp(magic, "GGUF", sizeof magic) != 0) {
        reason = "Projector file is not a GGUF.";
        return false;
    }
    return true;
}

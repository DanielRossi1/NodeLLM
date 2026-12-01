#include "stream-reader.hpp"
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <stdexcept>
#include <unistd.h>

LayerReader::LayerReader(const std::string &path) {
    fd_ = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd_ < 0) throw std::runtime_error("Streaming cannot open the model file: " + std::string(std::strerror(errno)));
}

LayerReader::~LayerReader() {
    if (fd_ >= 0) ::close(fd_);
}

void LayerReader::read_exact(uint64_t offset, uint64_t bytes, uint8_t *destination) const {
    uint64_t done = 0;
    while (done < bytes) {
        const size_t chunk = static_cast<size_t>(std::min<uint64_t>(bytes - done, 1u << 30));
        const ssize_t count = ::pread(fd_, destination + done, chunk, static_cast<off_t>(offset + done));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) throw std::runtime_error("Streaming read failed or the model file is shorter than its header");
        done += static_cast<uint64_t>(count);
    }
    // Streamed bytes are read once per pass; keeping them cached would only evict the resident data of other apps.
    ::posix_fadvise(fd_, static_cast<off_t>(offset), static_cast<off_t>(bytes), POSIX_FADV_DONTNEED);
}

// Sequential read bandwidth of one file, for choosing the streaming block size on a target device.
// Host or device build (no llama): g++ -std=c++17 -Wall -Wextra -Werror -I native native/storage-bench.cpp -o storage-bench
// Usage: storage-bench <file> [block_bytes=4194304] [total_bytes=1073741824] [runs=3] [start_offset=0]
// Each run drops the file's cached pages first (POSIX_FADV_DONTNEED, no root needed), so reads hit the storage.
#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <stdexcept>
#include <string>
#include <unistd.h>
#include <vector>

namespace {
struct Descriptor {
    int fd;
    ~Descriptor() { if (fd >= 0) ::close(fd); }
};

struct Options {
    std::string path;
    size_t block = size_t{4} << 20;
    uint64_t total = uint64_t{1} << 30;
    int runs = 3;
    uint64_t start = 0;
};

uint64_t parse_number(const char *text, const char *name) {
    char *end = nullptr;
    const unsigned long long value = std::strtoull(text, &end, 10);
    if (end == text || *end != '\0') throw std::invalid_argument(std::string("not a number: ") + name);
    return static_cast<uint64_t>(value);
}

Options parse(int argc, char **argv) {
    if (argc < 2) throw std::invalid_argument("usage: storage-bench <file> [block] [total] [runs] [start]");
    Options options;
    options.path = argv[1];
    if (argc > 2) options.block = static_cast<size_t>(parse_number(argv[2], "block_bytes"));
    if (argc > 3) options.total = parse_number(argv[3], "total_bytes");
    if (argc > 4) options.runs = static_cast<int>(parse_number(argv[4], "runs"));
    if (argc > 5) options.start = parse_number(argv[5], "start_offset");
    if (options.block == 0 || options.runs <= 0 || options.total == 0) throw std::invalid_argument("block, total and runs must be positive");
    return options;
}

/** One pass over [start, start + total) in `block` steps; returns elapsed seconds, or throws on a failed read. */
double run_once(int fd, const Options &options, std::vector<uint8_t> &buffer) {
    ::posix_fadvise(fd, static_cast<off_t>(options.start), static_cast<off_t>(options.total), POSIX_FADV_DONTNEED);
    const auto began = std::chrono::steady_clock::now();
    uint64_t done = 0;
    while (done < options.total) {
        const size_t want = static_cast<size_t>(std::min<uint64_t>(options.block, options.total - done));
        const ssize_t count = ::pread(fd, buffer.data(), want, static_cast<off_t>(options.start + done));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) throw std::runtime_error("read failed or the file ends before the requested range");
        done += static_cast<uint64_t>(count);
    }
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - began).count();
}
} // namespace

int main(int argc, char **argv) {
    try {
        const Options options = parse(argc, argv);
        const Descriptor file{::open(options.path.c_str(), O_RDONLY | O_CLOEXEC)};
        if (file.fd < 0) throw std::runtime_error("cannot open " + options.path);
        std::vector<uint8_t> buffer(options.block);
        std::printf("file=%s block=%zu total=%llu start=%llu runs=%d\n", options.path.c_str(), options.block,
            static_cast<unsigned long long>(options.total), static_cast<unsigned long long>(options.start), options.runs);
        std::vector<double> rates;
        for (int run = 1; run <= options.runs; ++run) {
            const double seconds = run_once(file.fd, options, buffer);
            const double mib_per_second = static_cast<double>(options.total) / (1024.0 * 1024.0) / seconds;
            rates.push_back(mib_per_second);
            std::printf("run=%d seconds=%.3f MiB_per_s=%.1f\n", run, seconds, mib_per_second);
        }
        std::sort(rates.begin(), rates.end());
        std::printf("median_MiB_per_s=%.1f min=%.1f max=%.1f\n", rates[rates.size() / 2], rates.front(), rates.back());
        return 0;
    } catch (const std::exception &error) {
        std::fprintf(stderr, "storage-bench: %s\n", error.what());
        return 1;
    }
}

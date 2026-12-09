// Sequential read bandwidth of one file at queue depths 1..N (concurrent block readers), with cold-read evidence.
// Host or device build (no llama): g++ -std=c++17 -Wall -Wextra -Werror -I native native/storage-bench.cpp -o storage-bench
// Usage: storage-bench <file> [block_bytes=4194304] [total_bytes=1073741824] [runs=3] [start_offset=0]
//        [--qd 1,2,3,4] [--io buffered|direct|auto]
// Each run drops the file's cached pages (POSIX_FADV_DONTNEED, no root needed; the return value is checked) and
// verifies with mincore that none are resident. /proc/self/io read_bytes counts bytes fetched from storage.
// --io direct opens with O_DIRECT (block, start and total must be multiples of 4096); auto probes it, else buffered.
#include "storage-bench-pass.hpp"

#include <cstdio>
#include <cstring>

namespace {
using storage_bench::IoMode;
using storage_bench::Options;

uint64_t parse_number(const std::string &text, const char *name) {
    char *end = nullptr;
    const unsigned long long value = std::strtoull(text.c_str(), &end, 10);
    if (text.empty() || end == text.c_str() || *end != '\0') throw std::invalid_argument(std::string("not a number: ") + name);
    return static_cast<uint64_t>(value);
}

Options parse(int argc, char **argv) {
    const char *usage = "usage: storage-bench <file> [block] [total] [runs] [start] [--qd 1,2,3,4] [--io buffered|direct|auto]";
    std::vector<std::string> positional;
    Options options;
    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        if (arg == "--qd" || arg == "--io") {
            if (++i >= argc) throw std::invalid_argument(usage);
            if (arg == "--qd") options.depths = storage_bench::parse_depth_list(argv[i]);
            else options.io = storage_bench::parse_io_mode(argv[i]);
        } else if (arg.rfind("--", 0) == 0 || positional.size() >= 5) {
            throw std::invalid_argument(usage);
        } else {
            positional.push_back(arg);
        }
    }
    if (positional.empty()) throw std::invalid_argument(usage);
    options.path = positional[0];
    if (positional.size() > 1) options.block = static_cast<size_t>(parse_number(positional[1], "block_bytes"));
    if (positional.size() > 2) options.total = parse_number(positional[2], "total_bytes");
    if (positional.size() > 3) options.runs = static_cast<int>(parse_number(positional[3], "runs"));
    if (positional.size() > 4) options.start = parse_number(positional[4], "start_offset");
    if (options.block == 0 || options.runs <= 0 || options.total == 0) throw std::invalid_argument("block, total and runs must be positive");
    return options;
}

} // namespace

int main(int argc, char **argv) {
    try {
        Options options = parse(argc, argv);
        std::string note;
        const IoMode io = storage_bench::resolve_io(options, note);
        storage_bench::Descriptor file{storage_bench::open_file(options.path, io == IoMode::Direct, note)};
        if (file.fd < 0) throw std::runtime_error(note);
        std::printf("file=%s block=%zu total=%llu start=%llu runs=%d io=%s%s\n", options.path.c_str(), options.block,
                    static_cast<unsigned long long>(options.total), static_cast<unsigned long long>(options.start), options.runs,
                    storage_bench::io_mode_name(io), note.empty() ? "" : (" (" + note + ")").c_str());
        for (int depth : options.depths) {
            std::vector<double> rates;
            for (int run = 1; run <= options.runs; ++run) {
                // Drop the cache, then prove it is empty before the pass and count what the pass fetched from storage.
                std::string error;
                const std::string dropped = storage_bench::drop_cache(file.fd, options.start, options.total);
                const long long before = storage_bench::resident_pages(file.fd, options.start, options.total, error);
                uint64_t storage_before = 0, storage_after = 0;
                storage_bench::proc_io_counter("read_bytes", storage_before);
                const double seconds = storage_bench::run_pass(file.fd, options, depth);
                storage_bench::proc_io_counter("read_bytes", storage_after);
                const long long after = storage_bench::resident_pages(file.fd, options.start, options.total, error);
                const double mib_per_second = static_cast<double>(options.total) / (1024.0 * 1024.0) / seconds;
                rates.push_back(mib_per_second);
                const uint64_t fetched = storage_after - storage_before;
                const bool cold = dropped.empty() && before == 0 && (io == IoMode::Direct || fetched >= options.total / 10 * 9);
                std::printf("qd=%d run=%d seconds=%.3f MiB_per_s=%.1f resident_before=%lld resident_after=%lld storage_read_bytes=%llu cold=%s%s%s\n",
                            depth, run, seconds, mib_per_second, before, after, static_cast<unsigned long long>(fetched),
                            cold ? "yes" : "no", dropped.empty() ? "" : " fadvise_error=", dropped.c_str());
            }
            std::sort(rates.begin(), rates.end());
            std::printf("qd=%d median_MiB_per_s=%.1f min=%.1f max=%.1f\n", depth, rates[rates.size() / 2], rates.front(), rates.back());
        }
        return 0;
    } catch (const std::exception &error) {
        std::fprintf(stderr, "storage-bench: %s\n", error.what());
        return 1;
    }
}

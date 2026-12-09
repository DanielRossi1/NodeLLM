// Host test for native/patches/unload-copied-pages: release_fragment unmaps a range from the process, and with the loader's
// live shard descriptor it also drops the range from the page cache (posix_fadvise DONTNEED). Page-cache residency is read
// with mincore through a second, untouched mapping. Needs the patched llama tree headers (src/).
#include "llama-mmap.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <random>
#include <string>
#include <sys/mman.h>
#include <unistd.h>
#include <vector>

static volatile unsigned long sink; // keeps the page-touching loop from being optimised away

static void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

static size_t cached_pages(const std::string &path, size_t size) {
    FILE *file = std::fopen(path.c_str(), "rb");
    expect(file != nullptr, "open for mincore");
    void *view = mmap(nullptr, size, PROT_READ, MAP_SHARED, fileno(file), 0);
    expect(view != MAP_FAILED, "mmap for mincore");
    std::vector<unsigned char> vec((size + sysconf(_SC_PAGESIZE) - 1) / sysconf(_SC_PAGESIZE));
    expect(mincore(view, size, vec.data()) == 0, "mincore");
    size_t count = 0;
    for (unsigned char flag : vec) count += flag & 1;
    munmap(view, size);
    std::fclose(file);
    return count;
}

int main() {
    const std::string path = "build/native-tests/unload-pages.bin";
    const size_t size = 16u << 20, pages = size / sysconf(_SC_PAGESIZE);
    {
        std::mt19937 random(7);
        std::vector<char> data(size);
        for (auto &byte : data) byte = static_cast<char>(random());
        std::ofstream out(path, std::ios::binary | std::ios::trunc);
        out.write(data.data(), static_cast<std::streamsize>(size));
        out.flush();
        FILE *sync = std::fopen(path.c_str(), "rb");
        fsync(fileno(sync)); // clean pages: only those can be dropped from the cache
        std::fclose(sync);
    }
    llama_file file(path.c_str(), "rb", false);
    llama_mmap map(&file, 0);
    for (size_t i = 0; i < size; i += 4096) sink = sink + static_cast<const unsigned char *>(map.addr())[i];
    expect(cached_pages(path, size) >= pages * 95 / 100, "the touched file is in the page cache");
    map.release_fragment(0, size, -1);
    expect(cached_pages(path, size) >= pages * 90 / 100, "without a descriptor the page cache keeps the range");
    const unsigned char probe = static_cast<const unsigned char *>(map.addr())[8192];
    map.release_fragment(0, size, file.file_id());
    const size_t left = cached_pages(path, size);
    std::printf("  page cache: %zu of %zu pages after release with the shard descriptor\n", left, pages);
    expect(left <= pages / 20, "with the descriptor the page cache drops the range");
    expect(static_cast<const unsigned char *>(map.addr())[8192] == probe, "released pages fault back with the same bytes");
    map.release_fragment(0, 1, file.file_id()); // empty page-aligned interior: a no-op
    std::remove(path.c_str());
    std::puts("unload pages tests passed");
    return 0;
}

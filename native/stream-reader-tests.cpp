// Host test for the explicit layer reader: exact pread into caller memory, errors on short files.
// Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/stream-reader-tests.cpp native/stream-reader.cpp
#include "stream-reader.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    const std::string path = "build/native-tests/stream-reader-fixture.bin";
    std::vector<unsigned char> content(10000);
    for (size_t i = 0; i < content.size(); ++i) content[i] = static_cast<unsigned char>((i * 7 + 3) % 251);
    {
        std::ofstream file(path, std::ios::binary);
        file.write(reinterpret_cast<const char *>(content.data()), static_cast<std::streamsize>(content.size()));
    }
    const LayerReader reader(path);
    std::vector<unsigned char> middle(3000);
    reader.read_exact(4096, middle.size(), middle.data());
    expect(std::equal(middle.begin(), middle.end(), content.begin() + 4096), "middle range matches the file");
    std::vector<unsigned char> tail(1000);
    reader.read_exact(9000, tail.size(), tail.data());
    expect(std::equal(tail.begin(), tail.end(), content.begin() + 9000), "range ending at EOF matches");
    bool short_read = false;
    std::vector<unsigned char> beyond(2000);
    try { reader.read_exact(9500, beyond.size(), beyond.data()); } catch (const std::runtime_error &) { short_read = true; }
    expect(short_read, "a range past EOF is an error, not silent zeros");
    bool missing = false;
    try { LayerReader absent("build/native-tests/does-not-exist.bin"); } catch (const std::runtime_error &) { missing = true; }
    expect(missing, "missing file is an error");
    std::remove(path.c_str());
    std::puts("streaming reader tests passed");
    return 0;
}

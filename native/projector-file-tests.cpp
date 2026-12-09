#include "projector-file.hpp"
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>
#include <unistd.h>

static void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); std::exit(1); } }

static std::string write_file(const std::string &name, const std::string &content) {
    std::ofstream(name, std::ios::binary) << content;
    return name;
}

int main() {
    std::string reason; uint64_t bytes = 0;
    expect(!projector_file_usable("", reason, bytes) && reason == "Projector file not found.", "empty path");
    expect(!projector_file_usable("/nonexistent/mmproj.gguf", reason, bytes), "missing file");
    expect(!projector_file_usable(".", reason, bytes), "directory");
    const std::string text = write_file("projector-file-test-text.bin", "not a model");
    expect(!projector_file_usable(text, reason, bytes) && reason == "Projector file is not a GGUF.", "wrong magic");
    const std::string tiny = write_file("projector-file-test-tiny.bin", "GG");
    expect(!projector_file_usable(tiny, reason, bytes) && bytes == 2, "short file");
    const std::string good = write_file("projector-file-test-good.gguf", std::string("GGUF") + std::string(64, '\0'));
    reason.clear();
    expect(projector_file_usable(good, reason, bytes) && reason.empty() && bytes == 68, "GGUF magic accepted");
    for (const auto &name : {text, tiny, good}) unlink(name.c_str());
    std::puts("projector-file tests passed");
}

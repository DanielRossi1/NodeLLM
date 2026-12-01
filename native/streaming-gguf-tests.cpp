// Host test: the GGUF header reader returns offsets that point at the real tensor bytes.
// Build with the host ggml objects (see tools/check.sh: build/native-tests/ggml-objs).
#include "ggml.h"
#include "gguf.h"
#include "streaming-gguf.hpp"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    const std::string path = "build/native-tests/streaming-fixture.gguf";
    ggml_context *context = ggml_init(ggml_init_params{4u * 1024u * 1024u, nullptr, false});
    expect(context != nullptr, "ggml context");
    const char *names[] = {"token_embd.weight", "blk.0.attn_q.weight", "blk.1.attn_norm.weight"};
    const int64_t lengths[] = {8, 16, 4};
    std::vector<ggml_tensor *> tensors;
    gguf_context *writer = gguf_init_empty();
    for (int index = 0; index < 3; ++index) {
        ggml_tensor *tensor = ggml_new_tensor_1d(context, GGML_TYPE_F32, lengths[index]);
        ggml_set_name(tensor, names[index]);
        float *values = static_cast<float *>(tensor->data);
        for (int64_t i = 0; i < lengths[index]; ++i) values[i] = static_cast<float>(index * 100 + i);
        gguf_add_tensor(writer, tensor);
        tensors.push_back(tensor);
    }
    expect(gguf_write_to_file(writer, path.c_str(), false), "fixture GGUF written");
    gguf_free(writer);

    const auto ranges = read_tensor_ranges(path);
    expect(ranges.size() == 3, "every tensor reported");
    std::ifstream file(path, std::ios::binary);
    for (size_t index = 0; index < ranges.size(); ++index) {
        const auto &range = ranges[index];
        expect(range.name == names[index], "tensor name read from the header");
        expect(range.size == ggml_nbytes(tensors[index]), "tensor size read from the header");
        std::vector<char> stored(range.size);
        file.seekg(static_cast<std::streamoff>(range.offset));
        file.read(stored.data(), static_cast<std::streamsize>(stored.size()));
        expect(file.good(), "offset lies inside the file");
        expect(std::memcmp(stored.data(), tensors[index]->data, stored.size()) == 0, "offset points at the tensor bytes");
    }
    expect(ranges[1].offset > ranges[0].offset, "tensors are laid out in order");

    bool missing = false;
    try { read_tensor_ranges("build/native-tests/does-not-exist.gguf"); } catch (const std::runtime_error &) { missing = true; }
    expect(missing, "missing file reports an error");

    ggml_free(context);
    std::remove(path.c_str());
    std::puts("streaming GGUF tests passed");
    return 0;
}

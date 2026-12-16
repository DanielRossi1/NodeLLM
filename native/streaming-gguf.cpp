#include "streaming-gguf.hpp"
#include "checked-add.hpp"
#include "gguf.h"
#include <memory>
#include <stdexcept>
#include <string>

namespace {
std::unique_ptr<gguf_context, decltype(&gguf_free)> open_header(const std::string &path) {
    gguf_init_params params{/*no_alloc=*/true, /*ctx=*/nullptr};
    return {gguf_init_from_file(path.c_str(), params), gguf_free};
}
} // namespace

std::vector<NamedRange> read_tensor_ranges(const std::string &path) {
    auto header = open_header(path);
    if (!header) throw std::runtime_error("Streaming cannot read the GGUF tensor layout");
    const auto dataOffset = static_cast<uint64_t>(gguf_get_data_offset(header.get()));
    const int64_t count = gguf_get_n_tensors(header.get());
    std::vector<NamedRange> ranges;
    ranges.reserve(static_cast<size_t>(count));
    for (int64_t id = 0; id < count; ++id) {
        uint64_t offset = 0;
        if (!checked_add_u64(dataOffset, static_cast<uint64_t>(gguf_get_tensor_offset(header.get(), id)), offset))
            throw std::runtime_error("GGUF tensor offset overflows the file offset");
        ranges.push_back(NamedRange{gguf_get_tensor_name(header.get(), id), offset,
            static_cast<uint64_t>(gguf_get_tensor_size(header.get(), id))});
    }
    return ranges;
}

int64_t read_graph_block_count(const std::string &path) {
    auto header = open_header(path);
    if (!header) return -1;
    const int64_t arch = gguf_find_key(header.get(), "general.architecture");
    if (arch < 0) return -1;
    const std::string prefix = gguf_get_val_str(header.get(), arch);
    const int64_t blocks = gguf_find_key(header.get(), (prefix + ".block_count").c_str());
    if (blocks < 0) return -1;
    const int64_t nextn = gguf_find_key(header.get(), (prefix + ".nextn_predict_layers").c_str());
    const int64_t total = gguf_get_val_u32(header.get(), blocks);
    const int64_t predicted = nextn < 0 ? 0 : gguf_get_val_u32(header.get(), nextn);
    return total >= predicted ? total - predicted : -1;
}

bool graph_repeats_blocks(const std::string &path) {
    auto header = open_header(path);
    if (!header) return false;
    const int64_t arch = gguf_find_key(header.get(), "general.architecture");
    if (arch < 0) return false;
    const int64_t loops = gguf_find_key(header.get(), (std::string(gguf_get_val_str(header.get(), arch)) + ".num_loops").c_str());
    return loops >= 0 && gguf_get_val_u32(header.get(), loops) > 1;
}

std::vector<NamedRange> read_graph_tensor_ranges(const std::string &path) {
    return without_unused_blocks(read_tensor_ranges(path), read_graph_block_count(path));
}

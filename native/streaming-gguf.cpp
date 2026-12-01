#include "streaming-gguf.hpp"
#include "gguf.h"
#include <memory>
#include <stdexcept>

std::vector<NamedRange> read_tensor_ranges(const std::string &path) {
    gguf_init_params params{/*no_alloc=*/true, /*ctx=*/nullptr};
    std::unique_ptr<gguf_context, decltype(&gguf_free)> header(gguf_init_from_file(path.c_str(), params), gguf_free);
    if (!header) throw std::runtime_error("Streaming cannot read the GGUF tensor layout");
    const auto dataOffset = static_cast<uint64_t>(gguf_get_data_offset(header.get()));
    const int64_t count = gguf_get_n_tensors(header.get());
    std::vector<NamedRange> ranges;
    ranges.reserve(static_cast<size_t>(count));
    for (int64_t id = 0; id < count; ++id) {
        ranges.push_back(NamedRange{gguf_get_tensor_name(header.get(), id),
            dataOffset + static_cast<uint64_t>(gguf_get_tensor_offset(header.get(), id)),
            static_cast<uint64_t>(gguf_get_tensor_size(header.get(), id))});
    }
    return ranges;
}

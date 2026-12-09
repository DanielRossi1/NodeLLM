// Host test (patched llama build, patch zz-p2-token-embd): an untied token_embd is neither prefetched nor read ahead, so a
// resident mmap load keeps its pages out of RAM until tokens use them, and generation still works.
// Usage: token-embd-llama-tests <model.gguf>. Prints a skip line (exit 0) when the model is tied.
// The file is mapped in several VMAs (madvise splits them), so residency is summed over every mapping of the file by offset.
// A/B: without the patch the same check fails (token_embd fully resident after load, 107.6 MiB on MiniCPM5-1B Q4_K_M).
#include "llama.h"
#include "ggml.h"
#include "gguf.h"
#include "prefix-snapshot-llama-test-util.hpp"
#include <fcntl.h>
#include <fstream>
#include <sys/mman.h>
#include <unistd.h>
#include <string>
#include <utility>
#include <vector>

// {resident bytes, total bytes} of the file range [offset, offset + length) across all mappings of [path] (mincore).
static std::pair<size_t, size_t> file_range_residency(const std::string &path, size_t offset, size_t length) {
    std::ifstream maps("/proc/self/maps");
    std::string line;
    const size_t page = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    size_t resident = 0, total = 0;
    while (std::getline(maps, line)) {
        if (line.find(path) == std::string::npos) continue;
        unsigned long begin = 0, end = 0, file_offset = 0;
        if (std::sscanf(line.c_str(), "%lx-%lx %*s %lx", &begin, &end, &file_offset) != 3) continue;
        const size_t lo = std::max<size_t>(offset, file_offset), hi = std::min<size_t>(offset + length, file_offset + (end - begin));
        if (hi <= lo) continue;
        const size_t first = (begin + (lo - file_offset)) / page * page, last = (begin + (hi - file_offset) + page - 1) / page * page;
        std::vector<unsigned char> vec((last - first) / page);
        if (mincore(reinterpret_cast<void *>(first), last - first, vec.data()) != 0) continue;
        for (unsigned char flag : vec) resident += (flag & 1) ? page : 0;
        total += hi - lo;
    }
    return {std::min(resident, total), total};
}

int main(int argc, char **argv) {
    expect(argc > 1, "usage: token-embd-llama-tests <model.gguf>");
    gguf_init_params info{true, nullptr};
    gguf_context *gguf = gguf_init_from_file(argv[1], info);
    expect(gguf != nullptr, "gguf reads");
    const int64_t embd = gguf_find_tensor(gguf, "token_embd.weight"), head = gguf_find_tensor(gguf, "output.weight");
    if (embd < 0 || head < 0) { gguf_free(gguf); std::puts("Token embedding checks skipped: the model is tied (no separate output.weight)"); return 0; }
    const size_t embd_bytes = gguf_get_tensor_size(gguf, embd);
    const size_t embd_offset = gguf_get_data_offset(gguf) + gguf_get_tensor_offset(gguf, embd);
    gguf_free(gguf);
    { const int fd = open(argv[1], O_RDONLY); posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED); close(fd); } // start from a cold page cache
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    ModelPtr model(llama_model_load_from_file(argv[1], params), llama_model_free);
    expect(model != nullptr, "model loads");
    const auto loaded = file_range_residency(argv[1], embd_offset, embd_bytes);
    std::printf("  token_embd %.1f MiB, resident after load %.1f MiB\n", embd_bytes / 1048576.0, loaded.first / 1048576.0);
    expect(loaded.first < embd_bytes / 10, "the untied token_embd stays out of the resident set after load");
    auto context_params = llama_context_default_params();
    context_params.n_ctx = 256; context_params.n_batch = 64; context_params.n_ubatch = 64; context_params.n_threads = 4;
    ContextPtr context(llama_init_from_model(model.get(), context_params), llama_free);
    expect(context != nullptr, "context");
    const auto *vocab = llama_model_get_vocab(model.get());
    std::vector<llama_token> tokens(64);
    const int count = llama_tokenize(vocab, "Hello, this is a short prompt to gather a few embedding rows.", 61, tokens.data(), 64, true, true);
    expect(count > 0, "tokenize");
    expect(llama_decode(context.get(), llama_batch_get_one(tokens.data(), count)) == 0, "decode");
    const auto logits = logits_of(context.get(), llama_vocab_n_tokens(vocab));
    for (float value : logits) expect(std::isfinite(value), "finite logits");
    const auto used = file_range_residency(argv[1], embd_offset, embd_bytes);
    std::printf("  token_embd resident after one prompt %.1f MiB\n", used.first / 1048576.0);
    expect(used.first > 0 && used.first < embd_bytes / 4, "a prompt touches only the rows of its own tokens (and their read-around)");
    std::puts("Token embedding checks passed: untied token_embd is not prefetched and still gathers correctly");
    return 0;
}

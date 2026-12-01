// Host benchmark (needs the patched llama build, see tools/streaming-host-tests.sh): prefill throughput of a real GGUF
// for resident and block-streamed weights, with and without the repacked CPU buffers. Prints one line per mode.
// Usage: streaming-prefill-bench <model.gguf> <mode> <tokens> <ubatch> [repetitions]
//   mode: resident | resident-plain | streamed-plain | streamed-repack
// The streamed modes use the smallest budget that streams every block (fixed bytes plus a 3-slot ring), like the phone's
// all-streamed case. "plain" is use_extra_bufts=false (the phone's streamed setting); "repack" keeps the default buffers.
#include "llama.h"
#include "streaming-setup.hpp"
#include "streaming-gguf.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <thread>
#include <string>
#include <vector>

struct Options {
    std::string path, mode;
    int tokens = 0, ubatch = 0, repetitions = 3;
};

static Options parse(int argc, char **argv) {
    if (argc < 5) throw std::runtime_error("usage: streaming-prefill-bench <model.gguf> <mode> <tokens> <ubatch> [repetitions]");
    Options options{argv[1], argv[2], std::atoi(argv[3]), std::atoi(argv[4]), argc > 5 ? std::atoi(argv[5]) : 3};
    if (options.tokens < 1 || options.ubatch < 1 || options.repetitions < 1) throw std::runtime_error("tokens, ubatch and repetitions must be positive");
    return options;
}

/** Bytes of the non-block tensors plus a 3-slot ring of the largest block: the smallest budget that streams every block. */
static uint64_t all_streamed_budget(const std::string &path) {
    uint64_t fixed = 0, largest_block = 0;
    for (const auto &group : group_layers(read_tensor_ranges(path))) {
        if (group.layer < 0) fixed += group.bytes();
        else largest_block = std::max<uint64_t>(largest_block, group.bytes());
    }
    return fixed + 3 * largest_block;
}

/** Seconds for one prefill of `tokens` synthetic tokens in chunks of `ubatch`, after the model and context exist. */
static double prefill_seconds(llama_context *context, int tokens, int ubatch, const std::vector<llama_token> &ids) {
    llama_memory_clear(llama_get_memory(context), true);
    const auto start = std::chrono::steady_clock::now();
    for (int offset = 0; offset < tokens; offset += ubatch) {
        const int count = std::min(ubatch, tokens - offset);
        if (llama_decode(context, llama_batch_get_one(const_cast<llama_token *>(ids.data()) + offset, count)) != 0)
            throw std::runtime_error("prefill decode failed");
    }
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
}

int main(int argc, char **argv) {
    try {
        const Options options = parse(argc, argv);
        const bool streamed = options.mode.rfind("streamed", 0) == 0;
        const bool repack = options.mode.find("plain") == std::string::npos;
        std::unique_ptr<StreamedWeights> weights;
        auto model_params = llama_model_default_params();
        model_params.n_gpu_layers = 0;
        model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
        model_params.mmap_prefetch = false;
        model_params.use_extra_bufts = repack;
        if (streamed) {
            weights = StreamedWeights::open(options.path, all_streamed_budget(options.path), 3);
            if (!weights) throw std::runtime_error("nothing to stream or the budget does not fit");
            model_params.tensor_preset = StreamedWeights::tensor_preset;
            model_params.tensor_preset_user_data = weights.get();
        }
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(options.path.c_str(), model_params), llama_model_free);
        if (!model) throw std::runtime_error("model does not load");
        auto context_params = llama_context_default_params();
        context_params.n_ctx = static_cast<uint32_t>(options.tokens + 64);
        context_params.n_batch = static_cast<uint32_t>(options.ubatch);
        context_params.n_ubatch = static_cast<uint32_t>(options.ubatch);
        context_params.n_threads = context_params.n_threads_batch = std::max(1u, std::thread::hardware_concurrency());
        if (weights) {
            context_params.cb_eval = streaming_eval_callback;
            context_params.cb_eval_user_data = weights.get();
        }
        std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), context_params), llama_free);
        if (!context) throw std::runtime_error("context does not initialize");
        const int32_t vocab = llama_vocab_n_tokens(llama_model_get_vocab(model.get()));
        std::vector<llama_token> ids(static_cast<size_t>(options.tokens));
        for (size_t i = 0; i < ids.size(); ++i) ids[i] = static_cast<llama_token>(1000 + (i * 7919) % (vocab - 1000));
        prefill_seconds(context.get(), options.tokens, options.ubatch, ids); // warm-up: page cache and buffers
        std::vector<double> seconds;
        for (int run = 0; run < options.repetitions; ++run) seconds.push_back(prefill_seconds(context.get(), options.tokens, options.ubatch, ids));
        std::sort(seconds.begin(), seconds.end());
        const double median = seconds[seconds.size() / 2];
        const uint64_t passes = (static_cast<uint64_t>(options.tokens) + options.ubatch - 1) / options.ubatch;
        std::printf("mode=%s tokens=%d ubatch=%d passes=%llu median_s=%.3f tok_per_s=%.2f threads=%u\n", options.mode.c_str(),
                    options.tokens, options.ubatch, static_cast<unsigned long long>(passes), median, options.tokens / median,
                    context_params.n_threads);
        return 0;
    } catch (const std::exception &error) {
        std::fprintf(stderr, "streaming-prefill-bench: %s\n", error.what());
        return 1;
    }
}

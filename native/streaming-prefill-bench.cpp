// Host benchmark, not built by a script. Needs the host libllama that tools/streaming-host-tests.sh builds ($L = its llama-host/bin,
// $S = the patched source tree, e.g. build/llama-patched); build by hand:
//   g++ -std=c++17 -O2 -pthread -I native -I $S/include -I $S/ggml/include -I $S/src native/streaming-prefill-bench.cpp native/stream-plan.cpp \
//     native/stream-reader.cpp native/stream-ring.cpp native/stream-weights.cpp native/streaming-gguf.cpp native/streaming-callback.cpp \
//     native/streaming-setup.cpp native/page-faults.cpp native/decode-meter.cpp native/host-tests/native-log-stub.cpp \
//     -L $L -lllama -lggml -lggml-base -Wl,-rpath,$L -o streaming-prefill-bench
// Prefill throughput of a real GGUF
// for resident and block-streamed weights, with and without the repacked CPU buffers. Prints one line per mode and depth.
// Usage: streaming-prefill-bench <model.gguf> <mode> <tokens> <ubatch> [repetitions] [--qd 1,2,3,4] [--io buffered|direct|auto] [--cold]
//   mode: resident | resident-plain | streamed-plain | streamed-repack
//   --qd: blocks in flight for streamed modes; the ring has qd + 2 slots (one computing, one filled ahead, qd in flight).
//         Resident modes ignore it and print qd=n/a.
//   --io: the streamed reader is buffered (LayerReader does not open O_DIRECT); direct is rejected, auto falls back to buffered.
//   --cold: before each measured repetition drop the model's page cache, prove it empty with mincore and count the
//         bytes fetched from storage (/proc/self/io read_bytes). Without it the repetitions run on a warm page cache.
// The streamed modes use the smallest budget that streams every block (fixed bytes plus qd + 2 ring slots), like the
// phone's all-streamed case. "plain" is use_extra_bufts=false (the phone's streamed setting); "repack" keeps the default buffers.
#include "llama.h"
#include "storage-bench-io.hpp"
#include "streaming-setup.hpp"
#include "streaming-gguf.hpp"
#include "streaming-prefill-bench-args.hpp"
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

/** Bytes of the non-block tensors plus `slots` ring slots of the largest block: the smallest budget that streams every block. */
static uint64_t all_streamed_budget(const std::string &path, size_t slots) {
    uint64_t fixed = 0, largest_block = 0;
    for (const auto &group : group_layers(read_tensor_ranges(path))) {
        if (group.layer < 0) fixed += group.bytes();
        else largest_block = std::max<uint64_t>(largest_block, group.bytes());
    }
    return fixed + static_cast<uint64_t>(slots) * largest_block;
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

/** Prefill repetitions for one mode and depth; with --cold each repetition starts with an empty page cache. */
static void run_mode(const Options &options, int depth) {
    const bool streamed = options.mode.rfind("streamed", 0) == 0;
    std::unique_ptr<StreamedWeights> weights;
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_params.mmap_prefetch = false;
    model_params.use_extra_bufts = options.mode.find("plain") == std::string::npos;  // "plain": use_extra_bufts=false
    if (streamed) {
        const size_t slots = static_cast<size_t>(depth) + 2;
        weights = StreamedWeights::open(options.path, all_streamed_budget(options.path, slots), slots);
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
    prefill_seconds(context.get(), options.tokens, options.ubatch, ids);  // warm-up: buffers, and page cache unless --cold

    const int fd = ::open(options.path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) throw std::runtime_error("cannot reopen " + options.path + " for cache control");
    const uint64_t file_bytes = static_cast<uint64_t>(::lseek(fd, 0, SEEK_END));
    std::vector<double> seconds;
    std::vector<uint64_t> storage;
    bool cold_proven = options.cold;
    std::string dropped;
    long long resident_before = -1;
    for (int run = 0; run < options.repetitions; ++run) {
        std::string error;
        if (options.cold) {
            dropped = storage_bench::drop_cache(fd, 0, file_bytes);
            resident_before = storage_bench::resident_pages(fd, 0, file_bytes, error);
            cold_proven = cold_proven && dropped.empty() && resident_before == 0;
        }
        uint64_t before = 0, after = 0;
        storage_bench::proc_io_counter("read_bytes", before);
        seconds.push_back(prefill_seconds(context.get(), options.tokens, options.ubatch, ids));
        storage_bench::proc_io_counter("read_bytes", after);
        storage.push_back(after - before);
    }
    ::close(fd);
    std::sort(seconds.begin(), seconds.end());
    std::sort(storage.begin(), storage.end());
    const double median = seconds[seconds.size() / 2];
    const uint64_t passes = (static_cast<uint64_t>(options.tokens) + options.ubatch - 1) / options.ubatch;
    const std::string qd = streamed ? std::to_string(depth) : "n/a";
    const std::string io = streamed ? storage_bench::io_mode_name(options.io) : "mmap";
    const char *cold_state = !options.cold ? "n/a" : cold_proven ? "yes" : "no";
    std::printf("mode=%s qd=%s io=%s tokens=%d ubatch=%d passes=%llu median_s=%.3f tok_per_s=%.2f threads=%u cold=%s "
                "resident_before=%lld storage_read_bytes_median=%llu%s%s\n",
                options.mode.c_str(), qd.c_str(), io.c_str(), options.tokens, options.ubatch, static_cast<unsigned long long>(passes),
                median, options.tokens / median, context_params.n_threads, cold_state, resident_before,
                static_cast<unsigned long long>(storage[storage.size() / 2]), dropped.empty() ? "" : " fadvise_error=", dropped.c_str());
}

int main(int argc, char **argv) {
    try {
        const Options options = parse(argc, argv);
        const bool streamed = options.mode.rfind("streamed", 0) == 0;
        for (int depth : streamed ? options.depths : std::vector<int>{0}) run_mode(options, depth);
        return 0;
    } catch (const std::exception &error) {
        std::fprintf(stderr, "streaming-prefill-bench: %s\n", error.what());
        return 1;
    }
}

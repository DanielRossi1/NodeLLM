// Native bench of the batching engine (built for Android by build/x10/p-batch/build-bench.sh, run from /data/local/tmp):
// aggregate decode speed for 1/2/4 lanes, inter-token latency of a decoding lane while another lane prefills a long prompt
// with the latency budget on and off, and the prefill time of a request that adopts the pinned prefix. Explicit small contexts.
#include "batch-llama-test-util.hpp"
#include "batch-engine.hpp"
#include <chrono>
#include <cstdlib>
#include <mutex>
#include <thread>

using Clock = std::chrono::steady_clock;

class TimedSink : public SlotSink {
public:
    bool cancelled() override { return false; }
    bool emit(const char *, size_t) override { std::lock_guard<std::mutex> lock(mutex); times.push_back(Clock::now()); return true; }
    std::mutex mutex;
    std::vector<Clock::time_point> times;
};

static double ms(Clock::duration d) { return std::chrono::duration<double, std::milli>(d).count(); }
static double percentile(std::vector<double> v, double q) { std::sort(v.begin(), v.end()); return v.empty() ? 0 : v[static_cast<size_t>(q * (v.size() - 1))]; }

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: batch-phone-bench model.gguf [threads] [master_ctx] [slot_ctx]\n"); return 2; }
    const int threads = argc > 2 ? std::atoi(argv[2]) : 4, master_ctx = argc > 3 ? std::atoi(argv[3]) : 2048, slot_ctx = argc > 4 ? std::atoi(argv[4]) : 1024;
    constexpr int kClients = 3;
    llama_backend_init();
    auto mp = llama_model_default_params(); mp.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], mp), llama_model_free);
    if (!model) { std::fprintf(stderr, "model\n"); return 1; }
    const auto *vocab = llama_model_get_vocab(model.get());
    auto params = app_params(master_ctx);
    params.n_threads = params.n_threads_batch = threads;
    apply_parallel_params(params, kClients, master_ctx, slot_ctx);
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), params), llama_free);
    if (!context) { std::fprintf(stderr, "context\n"); return 1; }
    BatchEngine batch(context.get(), kClients, master_ctx, slot_ctx);
    auto run = [&](const std::vector<llama_token> &prompt, bool master, TimedSink &sink, int maximum, size_t prefix = 0) {
        SlotRequest request{prompt, "", maximum, 0, "", master, prefix};
        return run_slot(batch, vocab, request, [](bool) { return greedy(); }, sink);
    };
    auto filler = [&](int lines, const char *tag) {
        std::string text = std::string(tag) + "\n";
        for (int i = 0; i < lines; ++i) text += "Item " + std::to_string(i) + ": a line of filler text for a long prompt.\n";
        return tokenize_text(vocab, text + "Summary:");
    };
    const auto short_prompt = tokenize_text(vocab, "Write a short story about a lighthouse keeper who finds a message in a bottle.");
    { TimedSink warm; run(short_prompt, false, warm, 6); } // warm-up
    for (const int lanes : {1, 2, 4}) { // aggregate decode speed, 48 tokens per lane
        std::vector<TimedSink> sinks(static_cast<size_t>(lanes));
        std::vector<std::thread> pool;
        const auto start = Clock::now();
        for (int i = 0; i < lanes; ++i) pool.emplace_back([&, i] { run(short_prompt, i == 0, sinks[static_cast<size_t>(i)], 48); });
        for (auto &t : pool) t.join();
        size_t tokens = 0; for (auto &s : sinks) tokens += s.times.size();
        std::printf("aggregate lanes=%d tokens=%zu wall=%.0f ms aggregate=%.2f t/s\n", lanes, tokens, ms(Clock::now() - start), tokens * 1000.0 / ms(Clock::now() - start));
    }
    const auto long_prompt = filler(24, "long");
    std::printf("long prompt tokens=%zu\n", long_prompt.size());
    for (const bool budget : {false, true, false, true}) { // ITL of a decoding lane while another lane prefills
        batch.group().set_latency_budget(budget);
        TimedSink decoder, prefiller;
        std::thread lane([&] { run(short_prompt, true, decoder, 90); });
        while (true) { std::lock_guard<std::mutex> lock(decoder.mutex); if (decoder.times.size() >= 10) break; }
        const auto begin = Clock::now();
        SlotResult prefill;
        std::thread other([&] { prefill = run(long_prompt, false, prefiller, 4); });
        other.join(); lane.join();
        const auto end = begin + std::chrono::milliseconds(prefill.prefill_ms);
        std::vector<double> itl; double worst = 0;
        for (size_t i = 1; i < decoder.times.size(); ++i)
            if (decoder.times[i] >= begin && decoder.times[i - 1] <= end) { itl.push_back(ms(decoder.times[i] - decoder.times[i - 1])); worst = std::max(worst, itl.back()); }
        std::printf("itl budget=%s prefill=%d ms samples=%zu median=%.0f p90=%.0f max=%.0f ms\n", budget ? "on" : "off", prefill.prefill_ms, itl.size(), percentile(itl, 0.5), percentile(itl, 0.9), worst);
    }
    batch.group().set_latency_budget(true);
    const auto system_tokens = filler(20, "system");
    auto with_question = [&](const char *q) { auto t = system_tokens; const auto tail = tokenize_text(vocab, q, false); t.insert(t.end(), tail.begin(), tail.end()); return t; };
    TimedSink s1, s2, s3;
    const auto first = run(with_question("\nQ: one?\nA:"), false, s1, 4, system_tokens.size());
    const auto second = run(with_question("\nQ: two?\nA:"), false, s2, 4, system_tokens.size());
    const auto plain = run(with_question("\nQ: three?\nA:"), false, s3, 4); // adopts too (no boundary needed)
    std::printf("prefix prompt=%zu pinned=%zu: first prefill=%d ms, adopting prefill=%d ms (reused %d), no-boundary request reused=%d prefill=%d ms\n",
                system_tokens.size() + 8, batch.prefix_size(), first.prefill_ms, second.prefill_ms, second.reused_tokens, plain.reused_tokens, plain.prefill_ms);
    llama_backend_free();
    return 0;
}

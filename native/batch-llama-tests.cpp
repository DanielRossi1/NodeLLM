// Continuous batching with a real GGUF (tools/batch-host-tests.sh): every lane's greedy output equals the same prompt
// decoded alone in a single-sequence context (or first differs at a documented near-tie), with concurrent lanes,
// a cancelled lane, a long prompt prefilled in chunks while other lanes decode, master-lane reuse and lane limits.
#include "batch-llama-test-util.hpp"
#include "batch-drift-util.hpp"
#include "batch-engine.hpp"
#include <cstdlib>
#include <thread>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

constexpr int kClients = 3, kMasterContext = 2048, kSlotContext = 1024, kMaximum = 24;
// Logit gaps under which a different greedy pick is a rounding near-tie, measured in main(): kTie for decode steps (0 when the
// model is row-invariant, so lanes must match exactly), kPrefillTie for prompts prefilled in different batch shapes.
static float kTie = 0, kPrefillTie = 0.05f;

static SlotResult run(BatchEngine &batch, const llama_vocab *vocab, const std::vector<llama_token> &prompt, bool master,
                      TestSink &sink, const std::string &owner = "", int maximum = kMaximum) {
    SlotRequest request{prompt, "", maximum, 0, owner, master};
    return run_slot(batch, vocab, request, [](bool) { return greedy(); }, sink);
}

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: batch-llama <model.gguf>\n"); return 2; }
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    if (!model) { std::printf("batch llama checks skipped: %s not loadable\n", argv[1]); return 0; }
    const auto *vocab = llama_model_get_vocab(model.get());
    auto params = app_params(kMasterContext);
    apply_parallel_params(params, kClients, kMasterContext, kSlotContext);
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), params), llama_free);
    check(context != nullptr, "parallel context allocated");
    if (!context) return EXIT_FAILURE;
    check(llama_n_ctx(context.get()) >= static_cast<uint32_t>(kMasterContext + kClients * kSlotContext), "unified KV for every lane");
    BatchEngine batch(context.get(), kClients, kMasterContext, kSlotContext);

    const std::vector<std::string> texts{
        "The capital of France is", "Write a short list of three fruits:\n1.",
        "def fibonacci(n):\n    \"\"\"Return the n-th Fibonacci number.\"\"\"\n", "Once upon a time, in a small village by the sea,"};
    std::vector<std::vector<llama_token>> prompts;
    std::vector<Reference> references;
    for (const auto &text : texts) { prompts.push_back(tokenize_text(vocab, text)); references.push_back(reference_run(model.get(), prompts.back(), kMaximum)); }
    const float rounding = batched_logit_error(model.get(), context.get(), prompts[0], prompts[2], 16);
    kTie = 2 * rounding;
    std::string chunked_text;
    for (int i = 0; i < 30; ++i) chunked_text += "Entry " + std::to_string(i) + ": some filler words to make the prompt several hundred tokens long.\n";
    const auto chunked_prompt = tokenize_text(vocab, chunked_text);
    const float chunking = max_abs_difference(prefill_logits(model.get(), app_params(2048), chunked_prompt, 256), prefill_logits(model.get(), app_params(2048), chunked_prompt, 64));
    kPrefillTie = std::max(0.05f, 2 * chunking);
    std::printf("batched vs single decode: max logit difference %.4f over 16 steps (near-tie gap < %.4f); prefill 256 vs 64 chunks: %.4f (near-tie gap < %.4f)\n", rounding, kTie, chunking, kPrefillTie);

    { // One lane at a time: the parallel context reproduces the single-sequence path.
        TestSink sink;
        const auto result = run(batch, vocab, prompts[0], false, sink);
        check(result.reason == 1 || result.reason == 0, "alone finished");
        check(same_or_near_tie(vocab, references[0], sink.text, kTie, "alone"), "alone equals reference");
        check(llama_memory_seq_pos_max(llama_get_memory(context.get()), result.seq) == -1, "client lane cleared after use");
    }
    { // Four concurrent lanes (master + three clients) decoded together.
        std::vector<TestSink> sinks(4);
        std::vector<std::thread> threads;
        for (int i = 0; i < 4; ++i) threads.emplace_back([&, i] { run(batch, vocab, prompts[static_cast<size_t>(i)], i == 0, sinks[static_cast<size_t>(i)]); });
        for (auto &thread : threads) thread.join();
        const char *names[] = {"master lane", "client lane 1", "client lane 2", "client lane 3"};
        for (size_t i = 0; i < 4; ++i) check(same_or_near_tie(vocab, references[i], sinks[i].text, kTie, names[i]), "concurrent lane equals reference");
        const auto telemetry = batch.group().telemetry();
        std::printf("concurrent: steps=%llu sampled=%llu max per step=%d (%.1f sampled tokens/s)\n",
                    static_cast<unsigned long long>(telemetry.steps), static_cast<unsigned long long>(telemetry.outputs),
                    telemetry.max_outputs, telemetry.outputs_per_second);
        check(telemetry.max_outputs == 4, "one step sampled all four lanes");
    }
    { // A lane cancelled mid-answer ends with reason 2 and a clear sequence; the lane decoding beside it is unaffected.
        TestSink cancelled(3), kept;
        SlotResult stopped;
        std::thread other([&] { run(batch, vocab, prompts[1], false, kept); });
        std::thread cancelling([&] { stopped = run(batch, vocab, prompts[2], false, cancelled); });
        other.join(); cancelling.join();
        check(stopped.reason == 2 && stopped.completion_tokens == 3, "cancelled after three tokens");
        check(llama_memory_seq_pos_max(llama_get_memory(context.get()), stopped.seq) == -1, "cancelled lane cleared");
        check(same_or_near_tie(vocab, references[1], kept.text, kTie, "beside a cancel"), "neighbour unaffected");
        check(batch.active() == 0, "every lane released");
    }
    { // A long prompt prefilled in chunks while two lanes decode (mixed prompt and decode steps).
        std::string long_text;
        for (int i = 0; i < 40; ++i) long_text += "Item " + std::to_string(i) + ": a line of filler text for a long prompt.\n";
        long_text += "Summary:";
        const auto long_prompt = tokenize_text(vocab, long_text);
        const auto long_reference = reference_run(model.get(), long_prompt, kMaximum);
        TestSink first, second, late;
        std::thread a([&] { run(batch, vocab, prompts[3], false, first, "", 48); });
        std::thread b([&] { run(batch, vocab, prompts[0], true, second, "", 48); });
        while (first.pieces < 2 || second.pieces < 2) std::this_thread::yield();
        const auto before = batch.group().telemetry();
        const auto result = run(batch, vocab, long_prompt, false, late);
        a.join(); b.join();
        const auto after = batch.group().telemetry();
        check(long_prompt.size() > 400 && result.prompt_tokens == static_cast<int>(long_prompt.size()), "long prompt");
        check(after.tokens - before.tokens > after.outputs - before.outputs, "prompt tokens shared steps with decodes");
        check(same_or_near_tie(vocab, long_reference, late.text, kPrefillTie, "chunked prefill"), "chunked prefill equals reference");
    }
    { // Master lane: the next prompt of the same owner extends the kept sequence; another owner starts clean.
        TestSink one, two, three;
        const auto first = run(batch, vocab, prompts[1], true, one, "master");
        auto extended = prompts[1]; // prompt + the answer the lane decoded + more text: the kept sequence is a prefix
        extended.insert(extended.end(), references[1].tokens.begin(), references[1].tokens.end());
        const auto tail = tokenize_text(vocab, " And then", false);
        extended.insert(extended.end(), tail.begin(), tail.end());
        const auto second = run(batch, vocab, extended, true, two, "master");
        check(first.reused_tokens == 0 && second.reused_tokens >= static_cast<int>(prompts[1].size()), "master prefix reused");
        check(same_or_near_tie(vocab, reference_run(model.get(), extended, kMaximum), two.text, kPrefillTie, "reused master lane"), "reuse equals reference");
        check(run(batch, vocab, extended, true, three, "someone else").reused_tokens == 0, "another owner starts clean");
    }
    { // Limits: a client lane holds slot_context tokens, the master lane the whole context.
        TestSink sink;
        bool refused = false;
        try { run(batch, vocab, prompts[0], false, sink, "", kSlotContext); } catch (const std::runtime_error &) { refused = true; }
        check(refused && batch.active() == 0, "client lane limit enforced and lane released");
        check(run(batch, vocab, prompts[0], true, sink, "", 8).reason == 1, "master lane accepts more");
    }
    llama_backend_free();
    if (failures) return EXIT_FAILURE;
    std::printf("batch llama checks passed (%s)\n", argv[1]);
    return EXIT_SUCCESS;
}

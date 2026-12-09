// Shared pinned prefix lane with a real GGUF (tools/batch-host-tests.sh): the first request with a system prefix pins it,
// later lanes adopt it with a sequence copy and decode the same greedy text as a full prefill, concurrent adopters
// share the cells, a different prefix replaces the pinned one, and an oversized prefix is refused.
#include "batch-llama-test-util.hpp"
#include "batch-engine.hpp"
#include <cstdlib>
#include <thread>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

constexpr int kClients = 2, kMasterContext = 2048, kSlotContext = 1024, kMaximum = 16;

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: batch-prefix-llama <model.gguf>\n"); return 2; }
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    if (!model) { std::printf("batch prefix checks skipped: %s not loadable\n", argv[1]); return 0; }
    const auto *vocab = llama_model_get_vocab(model.get());
    auto params = app_params(kMasterContext);
    apply_parallel_params(params, kClients, kMasterContext, kSlotContext);
    std::unique_ptr<llama_context, decltype(&llama_free)> context(llama_init_from_model(model.get(), params), llama_free);
    check(context != nullptr, "parallel context allocated");
    if (!context) return EXIT_FAILURE;
    check(llama_n_seq_max(context.get()) == static_cast<uint32_t>(kClients + 2) && llama_n_ctx(context.get()) >= static_cast<uint32_t>(kMasterContext + (kClients + 1) * kSlotContext), "lanes plus the prefix lane");
    BatchEngine batch(context.get(), kClients, kMasterContext, kSlotContext);
    auto memory = llama_get_memory(context.get());
    const int pinned = kClients + 1;

    auto system_text = [](const char *name) {
        std::string text = std::string("You are the ") + name + " assistant. Rules:\n";
        for (int i = 0; i < 30; ++i) text += "Rule " + std::to_string(i) + ": answer briefly and keep the facts exact.\n";
        return text;
    };
    auto build = [&](const std::string &system, const char *question) {
        auto tokens = tokenize_text(vocab, system);
        const size_t boundary = tokens.size();
        const auto tail = tokenize_text(vocab, question, false);
        tokens.insert(tokens.end(), tail.begin(), tail.end());
        return std::make_pair(tokens, boundary);
    };
    const auto [first, boundary] = build(system_text("first"), "\nQuestion: name a colour.\nAnswer:");
    const auto [second, same_boundary] = build(system_text("first"), "\nQuestion: name an animal.\nAnswer:");
    check(boundary == same_boundary && boundary > 200 && boundary < kSlotContext, "shared prefix of the two prompts");
    const auto first_reference = reference_run(model.get(), first, kMaximum), second_reference = reference_run(model.get(), second, kMaximum);
    auto run = [&](const std::vector<llama_token> &prompt, size_t prefix, bool master, TestSink &sink) {
        SlotRequest request{prompt, "", kMaximum, 0, "", master, prefix};
        return run_slot(batch, vocab, request, [](bool) { return greedy(); }, sink);
    };
    const float tie = 1e-3f;

    TestSink one, two, three, four;
    const auto a = run(first, boundary, false, one);
    check(a.reused_tokens == 0 && batch.prefix_size() == boundary, "first request pins its prefix");
    check(llama_memory_seq_pos_max(memory, pinned) + 1 == static_cast<llama_pos>(boundary), "pinned lane holds exactly the prefix");
    check(same_or_near_tie(vocab, first_reference, one.text, tie, "pinning request"), "pinning request equals reference");
    const auto b = run(second, boundary, false, two);
    check(b.reused_tokens == static_cast<int>(boundary), "second request adopts the whole prefix");
    check(same_or_near_tie(vocab, second_reference, two.text, tie, "adopting request"), "adopting request equals reference");
    std::printf("prefill %d ms (pins) -> %d ms (adopts %zu of %zu tokens)\n", a.prefill_ms, b.prefill_ms, boundary, first.size());
    check(llama_memory_seq_pos_max(memory, b.seq) == -1 && llama_memory_seq_pos_max(memory, pinned) + 1 == static_cast<llama_pos>(boundary), "adopter cleared, prefix still pinned");
    { // Two adopters at once (client and master lane) share the pinned cells and keep their own outputs apart.
        // Lanes decode bit-identically to a solo run except that a lane released mid-run leaves free cells below the other
        // lane's cells; the next token then lands at a lower cell and the fused attention sums in cell order, so a near-tie
        // may flip (gap 0.0159 measured, build/x10/p-bisect/REPORT.txt). The bound is the prefill rounding floor of batch-llama.
        const float cell_order_tie = 0.05f;
        std::thread other([&] { run(first, boundary, false, three); });
        const auto master = run(second, boundary, true, four);
        other.join();
        check(master.reused_tokens == static_cast<int>(boundary), "master lane adopts too");
        check(same_or_near_tie(vocab, first_reference, three.text, cell_order_tie, "concurrent adopter"), "concurrent client equals reference");
        check(same_or_near_tie(vocab, second_reference, four.text, cell_order_tie, "master adopter"), "master adopter equals reference");
    }
    { // A different system prefix replaces the pinned one; the old prompt is then a miss again.
        const auto [other, other_boundary] = build(system_text("second"), "\nQuestion: name a colour.\nAnswer:");
        TestSink sink, again;
        check(run(other, other_boundary, false, sink).reused_tokens == 0 && batch.prefix_size() == other_boundary, "another prefix replaces the pinned one");
        check(run(first, boundary, false, again).reused_tokens == 0 && batch.prefix_size() == boundary, "the old prefix pins again on its next request");
    }
    { // Refusals: a prefix above the lane size is not pinned, and a prompt equal to the prefix keeps a token to decode.
        TestSink sink;
        check(!batch.prefix_accepts(kSlotContext + 1) && !batch.prefix_accepts(0), "oversized or empty prefix refused");
        const size_t before = batch.prefix_size();
        check(run(first, 0, false, sink).reused_tokens == static_cast<int>(before), "no boundary: still adopts the pinned prefix");
        std::vector<llama_token> exact(first.begin(), first.begin() + static_cast<std::ptrdiff_t>(before));
        TestSink exact_sink;
        check(run(exact, 0, false, exact_sink).reused_tokens == 0, "a prompt that is only the prefix does not adopt it");
    }
    check(batch.active() == 0, "every lane released");
    llama_backend_free();
    if (failures) return EXIT_FAILURE;
    std::printf("batch prefix checks passed (%s)\n", argv[1]);
    return EXIT_SUCCESS;
}

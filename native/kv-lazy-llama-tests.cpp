// Host test (needs a patched llama build with the lazy-zero KV buffer, native/patches/zz-p2-kv-lazy-8bb3cf0.patch):
//  - a lazily zero-filled KV cache gives bit-identical logits and greedy continuation to the plain allocation;
//  - only the written pages are resident, clear(data) and trim hand them back, and nothing changes after a re-fill.
// Usage: kv-lazy-llama-tests <model.gguf> [context]. Returns 0 on success.
#include "llama.h"
#include "llama-ext.h"
#include "prefix-snapshot-llama-test-util.hpp"
#include <cstring>
#include <string>

static size_t kv_total(llama_context *context) {
    size_t total = 0;
    for (const auto &[type, memory] : llama_get_memory_breakdown(context)) { (void) type; total += memory.context; }
    return total;
}

static ContextPtr make(llama_model *model, uint32_t n_ctx, bool lazy) {
    llama_kv_lazy_zero_set(lazy);
    auto params = llama_context_default_params();
    params.n_ctx = n_ctx; params.n_batch = 128; params.n_ubatch = 128; params.n_threads = 4; params.n_threads_batch = 4;
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
    auto context = ContextPtr(llama_init_from_model(model, params), llama_free);
    expect(context != nullptr, "context");
    return context;
}

static std::vector<llama_token> tokens_of(const llama_vocab *vocab, const std::string &text) {
    std::vector<llama_token> tokens(text.size() + 8);
    const int count = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    expect(count > 0, "tokenize");
    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

static void decode(llama_context *context, std::vector<llama_token> &tokens, size_t from) {
    for (size_t at = from; at < tokens.size();) {
        const size_t count = std::min<size_t>(128, tokens.size() - at);
        expect(llama_decode(context, llama_batch_get_one(tokens.data() + at, static_cast<int32_t>(count))) == 0, "decode");
        at += count;
    }
}

static llama_token argmax(llama_context *context, int32_t vocab) {
    const auto logits = logits_of(context, vocab);
    return static_cast<llama_token>(std::max_element(logits.begin(), logits.end()) - logits.begin());
}

int main(int argc, char **argv) {
    expect(argc > 1, "usage: kv-lazy-llama-tests <model.gguf> [context]");
    const uint32_t n_ctx = argc > 2 ? static_cast<uint32_t>(std::atoi(argv[2])) : 4096;
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    ModelPtr model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    expect(model != nullptr, "model loads");
    const auto *vocab = llama_model_get_vocab(model.get());
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    std::string text;
    for (int i = 0; i < 60; ++i) text += "The quick brown fox " + std::to_string(i) + " jumps over the lazy dog. ";
    auto prompt = tokens_of(vocab, text);
    expect(prompt.size() > 300, "prompt long enough");
    prompt.resize(300);

    // Reference run: plain allocation, prompt then 16 greedy tokens.
    auto plain = make(model.get(), n_ctx, false);
    auto plain_tokens = prompt;
    decode(plain.get(), plain_tokens, 0);
    const auto plain_logits = logits_of(plain.get(), n_vocab);
    const size_t plain_resident = llama_memory_resident_bytes(llama_get_memory(plain.get()));
    std::vector<llama_token> plain_answer;
    for (int i = 0; i < 16; ++i) {
        const llama_token next = argmax(plain.get(), n_vocab);
        plain_answer.push_back(next);
        std::vector<llama_token> one = {next};
        decode(plain.get(), one, 0);
    }
    plain.reset();

    auto lazy = make(model.get(), n_ctx, true);
    auto *memory = llama_get_memory(lazy.get());
    const size_t total = kv_total(lazy.get());
    expect(llama_memory_resident_bytes(memory) < total / 20, "a fresh lazy cache is almost entirely non-resident");
    auto lazy_tokens = prompt;
    decode(lazy.get(), lazy_tokens, 0);
    const auto lazy_logits = logits_of(lazy.get(), n_vocab);
    expect(std::memcmp(plain_logits.data(), lazy_logits.data(), plain_logits.size() * sizeof(float)) == 0, "logits are bit-identical");
    const size_t after_prompt = llama_memory_resident_bytes(memory);
    std::printf("  total KV %.1f MiB, plain resident %.1f MiB, lazy resident after 300 tokens %.1f MiB\n",
                total / 1048576.0, plain_resident / 1048576.0, after_prompt / 1048576.0);
    // F16 without flash attention stores V transposed (one row per embedding element, cells inside the row): a short prompt still
    // touches one page of every row, so the saving grows with the context. K is contiguous per cell and saves almost everything.
    expect(after_prompt < total * 3 / 4 && after_prompt > 0, "only the written part is resident");
    expect(llama_memory_bytes_per_token(memory) * n_ctx <= total && llama_memory_bytes_per_token(memory) > 0, "bytes per token is consistent");
    for (int i = 0; i < 16; ++i) {
        const llama_token next = argmax(lazy.get(), n_vocab);
        expect(next == plain_answer[static_cast<size_t>(i)], "greedy continuation is identical");
        std::vector<llama_token> one = {next};
        decode(lazy.get(), one, 0);
    }

    // trim: after dropping everything past the first 128 tokens the tail goes back to the kernel.
    const size_t before_trim = llama_memory_resident_bytes(memory);
    llama_memory_seq_rm(memory, 0, 128, -1);
    const size_t released = llama_memory_trim(memory);
    const size_t after_trim = llama_memory_resident_bytes(memory);
    std::printf("  trim released %.1f MiB (resident %.1f -> %.1f MiB)\n", released / 1048576.0, before_trim / 1048576.0, after_trim / 1048576.0);
    expect(released > 0 && after_trim < before_trim, "trim releases the unused tail");
    // Re-decode the dropped part: logits must equal the reference again (released pages read as zeros and are rewritten).
    std::vector<llama_token> again(prompt.begin() + 128, prompt.end());
    decode(lazy.get(), again, 0); // same chunk boundaries as the reference (128 + 128 + 44) so the batches are identical
    const auto refilled = logits_of(lazy.get(), n_vocab);
    expect(std::memcmp(plain_logits.data(), refilled.data(), plain_logits.size() * sizeof(float)) == 0, "logits after trim and refill are bit-identical");

    llama_memory_clear(memory, true);
    expect(llama_memory_resident_bytes(memory) < total / 20, "clear(data) returns the pages");
    auto fresh = prompt;
    decode(lazy.get(), fresh, 0);
    const auto cleared = logits_of(lazy.get(), n_vocab);
    expect(std::memcmp(plain_logits.data(), cleared.data(), plain_logits.size() * sizeof(float)) == 0, "logits after clear are bit-identical");
    // A longer context: the same 300 tokens now touch a small share of the (never allocated) buffer.
    lazy.reset();
    auto wide = make(model.get(), n_ctx * 4, true);
    auto wide_tokens = prompt;
    decode(wide.get(), wide_tokens, 0);
    const size_t wide_total = kv_total(wide.get()), wide_resident = llama_memory_resident_bytes(llama_get_memory(wide.get()));
    std::printf("  context %u: total KV %.1f MiB, resident after 300 tokens %.1f MiB\n", n_ctx * 4, wide_total / 1048576.0, wide_resident / 1048576.0);
    expect(wide_resident < wide_total * 3 / 10, "a long context stays mostly non-resident");
    std::puts("KV lazy-zero checks passed: bit-identical logits and greedy tokens, resident pages follow the written cells, trim and clear release them");
    return 0;
}

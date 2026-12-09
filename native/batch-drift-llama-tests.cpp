// Where does batched decoding differ from single-token decoding, if it does (tools/batch-host-tests.sh)? A lane decoded
// beside another lane is compared with the same lane alone: every F32 tensor row is hashed through cb_eval and the first
// differing op is named (diagnostic), then the logits are compared as a KL divergence. With `exact` the model must be
// row-invariant: KL <= 1e-6 and bit-identical logits at every step (the batch-invariant patch, batches up to 64 rows).
#include "batch-llama-test-util.hpp"
#include "batch-drift-util.hpp"
#include <cstdlib>
#include <cstring>
#include <map>

static int failures = 0;
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: batch-drift-llama <model.gguf> [exact]\n"); return 2; }
    const bool exact = argc > 2 && std::strcmp(argv[2], "exact") == 0;
    llama_backend_init();
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(llama_model_load_from_file(argv[1], model_params), llama_model_free);
    if (!model) { std::printf("batch drift checks skipped: %s not loadable\n", argv[1]); return 0; }
    const auto *vocab = llama_model_get_vocab(model.get());
    const int vocab_size = llama_vocab_n_tokens(vocab);
    RowHasher solo_hash, batch_hash;
    auto solo_params = app_params(512), batch_params = app_params(512);
    solo_params.cb_eval = batch_params.cb_eval = RowHasher::callback;
    solo_params.cb_eval_user_data = &solo_hash; batch_params.cb_eval_user_data = &batch_hash;
    batch_params.n_seq_max = 2; batch_params.kv_unified = true;
    std::unique_ptr<llama_context, decltype(&llama_free)> solo(llama_init_from_model(model.get(), solo_params), llama_free);
    std::unique_ptr<llama_context, decltype(&llama_free)> batched(llama_init_from_model(model.get(), batch_params), llama_free);
    if (!solo || !batched) { std::fprintf(stderr, "FAIL contexts\n"); return EXIT_FAILURE; }
    auto a = tokenize_text(vocab, "The capital of France is"), b = tokenize_text(vocab, "def fibonacci(n):\n    ");
    auto decode_rows = [&](llama_context *context, const std::vector<std::pair<llama_token, int>> &rows, llama_pos pos_a, llama_pos pos_b, RowHasher *hasher) {
        llama_batch batch = llama_batch_init(64, 0, 1);
        for (const auto &[token, seq] : rows) {
            const int k = batch.n_tokens++;
            batch.token[k] = token; batch.pos[k] = seq == 0 ? pos_a : pos_b; batch.n_seq_id[k] = 1; batch.seq_id[k][0] = seq; batch.logits[k] = 1;
        }
        if (hasher) { hasher->n_tokens = batch.n_tokens; hasher->hashes.clear(); }
        const int status = llama_decode(context, batch);
        llama_batch_free(batch);
        if (status) throw std::runtime_error("drift decode");
    };
    { llama_batch one = llama_batch_init(64, 0, 1);
      for (size_t i = 0; i < a.size(); ++i) { const int k = one.n_tokens++; one.token[k] = a[i]; one.pos[k] = static_cast<llama_pos>(i); one.n_seq_id[k] = 1; one.seq_id[k][0] = 0; one.logits[k] = i + 1 == a.size(); }
      if (llama_decode(solo.get(), one)) return EXIT_FAILURE;
      llama_batch_free(one); }
    // Batched prefill of both lanes in one batch, then lockstep decode with the first decode step hashed.
    { llama_batch batch = llama_batch_init(64, 0, 1);
      for (size_t i = 0; i < a.size(); ++i) { const int k = batch.n_tokens++; batch.token[k] = a[i]; batch.pos[k] = static_cast<llama_pos>(i); batch.n_seq_id[k] = 1; batch.seq_id[k][0] = 0; batch.logits[k] = i + 1 == a.size(); }
      for (size_t i = 0; i < b.size(); ++i) { const int k = batch.n_tokens++; batch.token[k] = b[i]; batch.pos[k] = static_cast<llama_pos>(i); batch.n_seq_id[k] = 1; batch.seq_id[k][0] = 1; batch.logits[k] = i + 1 == b.size(); }
      if (llama_decode(batched.get(), batch)) return EXIT_FAILURE;
      llama_batch_free(batch); }
    auto argmax = [&](const float *l) { return static_cast<llama_token>(std::max_element(l, l + vocab_size) - l); };
    llama_token next_a = argmax(llama_get_logits_ith(solo.get(), -1)), next_b = argmax(llama_get_logits_ith(batched.get(), static_cast<int32_t>(a.size() + b.size() - 1)));
    llama_pos pos_a = static_cast<llama_pos>(a.size()), pos_b = static_cast<llama_pos>(b.size());
    double worst_kl = 0, worst_logit = 0;
    size_t differing = 0, compared = 0;
    std::string first_name;
    for (int step = 0; step < 12; ++step) {
        solo_hash.row = 0; batch_hash.row = 0;
        decode_rows(solo.get(), {{next_a, 0}}, pos_a, 0, &solo_hash);
        decode_rows(batched.get(), {{next_a, 0}, {next_b, 1}}, pos_a, pos_b, &batch_hash);
        const float *alone = llama_get_logits_ith(solo.get(), 0), *lane = llama_get_logits_ith(batched.get(), 0);
        worst_kl = std::max(worst_kl, kl_divergence(alone, lane, vocab_size));
        for (int i = 0; i < vocab_size; ++i) worst_logit = std::max(worst_logit, static_cast<double>(std::fabs(alone[i] - lane[i])));
        if (step == 0) { // bisect on the first decode: both runs list the tensors in graph order
            std::map<std::string, std::vector<const RowHasher::Entry *>> solo_by_name; // k-th tensor of a name pairs with the k-th of the other run
            for (const auto &entry : solo_hash.hashes) solo_by_name[entry.name].push_back(&entry);
            std::map<std::string, size_t> seen;
            for (const auto &entry : batch_hash.hashes) {
                const auto &candidates = solo_by_name[entry.name];
                const size_t index = seen[entry.name]++;
                if (index >= candidates.size()) continue;
                const auto &other = *candidates[index];
                // Tensors of another length (attention rows span every lane's cells) cannot be compared bytewise.
                if (entry.ne0 != other.ne0 || entry.ne2 != other.ne2 || entry.ne3 != other.ne3) continue;
                ++compared;
                if (entry.hash == other.hash) continue;
                if (differing++ < 4) { first_name += (first_name.empty() ? "" : ", ") + entry.name; }
            }
        }
        next_a = argmax(alone); next_b = argmax(llama_get_logits_ith(batched.get(), 1)); ++pos_a; ++pos_b;
    }
    std::printf("drift: %zu tensors compared, %zu differ%s%s; max logit difference %.6f, KL max %.3e over 12 steps\n", compared, differing,
                differing ? ", first differing: " : "", first_name.c_str(), worst_logit, worst_kl);
    check(compared > 50, "enough tensors compared");
    // The tensor hashes only locate the first op that differs; some views alias padded or neighbouring cells, so the gate is the logits.
    if (exact) { check(worst_kl <= 1e-6, "exact: KL <= 1e-6"); check(worst_logit == 0, "exact: logits bit-identical"); }
    // Prefill chunking is not row-invariant above the invariance limit: report its size, it is the tie of chunked-prefill tests.
    std::string long_text;
    for (int i = 0; i < 30; ++i) long_text += "Entry " + std::to_string(i) + ": some filler words to make the prompt several hundred tokens long.\n";
    const auto long_prompt = tokenize_text(vocab, long_text);
    const auto whole = prefill_logits(model.get(), app_params(2048), long_prompt, 256), pieces = prefill_logits(model.get(), app_params(2048), long_prompt, 64);
    std::printf("prefill chunking 256 vs 64: KL %.3e\n", kl_divergence(whole.data(), pieces.data(), vocab_size));
    llama_backend_free();
    if (failures) return EXIT_FAILURE;
    std::printf("batch drift checks passed (%s%s)\n", argv[1], exact ? ", exact" : "");
    return EXIT_SUCCESS;
}

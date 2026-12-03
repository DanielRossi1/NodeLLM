#include "draft-model.hpp"
#include "llama-log.hpp"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace {
double since(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
}
}  // namespace

bool DraftModel::same_vocabulary(const llama_model *a, const llama_model *b) {
    const llama_vocab *va = llama_model_get_vocab(a), *vb = llama_model_get_vocab(b);
    const int32_t n = llama_vocab_n_tokens(va);
    if (n != llama_vocab_n_tokens(vb)) return false;
    for (int32_t t = 0; t < n; ++t) {
        const char *x = llama_vocab_get_text(va, t), *y = llama_vocab_get_text(vb, t);
        if (!x || !y ? x != y : std::strcmp(x, y) != 0) return false;
    }
    return true;
}

std::unique_ptr<DraftModel> DraftModel::open(const std::string &path, int32_t n_ctx, int32_t threads) {
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    std::unique_ptr<DraftModel> draft(new DraftModel());
    draft->model_.reset(llama_model_load_from_file(path.c_str(), model_params));
    if (!draft->model_) return nullptr;
    auto params = llama_context_default_params();
    params.n_ctx = static_cast<uint32_t>(n_ctx);
    params.n_batch = params.n_ubatch = 512;
    params.n_threads = params.n_threads_batch = threads;
    params.n_outputs_max = 1;
    draft->ctx_.reset(llama_init_from_model(draft->model_.get(), params));
    if (!draft->ctx_) return nullptr;
    draft->recurrent_ = llama_model_is_recurrent(draft->model_.get()) || llama_model_is_hybrid(draft->model_.get());
    draft->n_vocab_ = llama_vocab_n_tokens(llama_model_get_vocab(draft->model_.get())), draft->n_batch_ = static_cast<int32_t>(params.n_batch);
    return draft;
}

std::unique_ptr<DraftModel> DraftModel::create(llama_context *target, const std::string &path, int32_t n_ctx, int32_t threads) {
    if (!target) return nullptr;
    auto draft = open(path, n_ctx, threads);
    if (!draft) return nullptr;
    if (!same_vocabulary(draft->model_.get(), llama_get_model(target))) { record_native_log("draft model refused: vocabulary differs"); return nullptr; }
    draft->target_ = target;
    attach_drafter(target, draft.get());
    record_native_log("draft model ready n_ctx=" + std::to_string(n_ctx));
    return draft;
}

DraftModel::~DraftModel() { if (target_) detach_drafter(target_, this); }

void DraftModel::decoded(const llama_batch &batch) {
    if (batch.n_tokens <= 0 || !batch.token) return;
    const llama_pos last = llama_memory_seq_pos_max(llama_get_memory(target_), 0);  // target_ is set: only create() binds
    const size_t start = batch.pos ? static_cast<size_t>(batch.pos[0]) : static_cast<size_t>(std::max<llama_pos>(0, last - batch.n_tokens + 1));
    committed_.resize(std::min(committed_.size(), start));
    committed_.insert(committed_.end(), batch.token, batch.token + batch.n_tokens);
}

std::vector<llama_token> DraftModel::draft(llama_token last, int count) {
    std::vector<float> unused;
    return draft_gated(last, count, 0.0f, unused);
}std::vector<llama_token> DraftModel::draft_gated(llama_token last, int count, float min_chain, std::vector<float> &confidence) {
    const llama_pos fed = llama_memory_seq_pos_max(llama_get_memory(target_), 0) + 1;  // rejected tail rows are not counted
    if (committed_.size() < static_cast<size_t>(fed)) { confidence.clear(); return {}; }  // the mirror missed a decode
    std::vector<llama_token> sequence(committed_.begin(), committed_.begin() + fed);
    sequence.push_back(last);
    return propose(sequence, count, min_chain, confidence);
}

void DraftModel::reset() {
    llama_memory_clear(llama_get_memory(ctx_.get()), true);
    tokens_.clear();
    snapshots_.clear();
}

void DraftModel::snapshot() {
    if (!recurrent_) return;
    auto &data = snapshots_[tokens_.size()];
    data.resize(llama_state_seq_get_size_ext(ctx_.get(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY));
    if (llama_state_seq_get_data_ext(ctx_.get(), data.data(), data.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) != data.size())
        snapshots_.erase(tokens_.size());
}

bool DraftModel::rollback(size_t keep) {
    if (keep >= tokens_.size()) return true;
    const auto it = snapshots_.find(keep);
    if (recurrent_ && (it == snapshots_.end() ||
        llama_state_seq_set_data_ext(ctx_.get(), it->second.data(), it->second.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == 0)) return false;
    if (!llama_memory_seq_rm(llama_get_memory(ctx_.get()), 0, static_cast<llama_pos>(keep), -1)) return false;
    tokens_.resize(keep);
    snapshots_.erase(snapshots_.upper_bound(keep), snapshots_.end());
    return true;
}

bool DraftModel::decode(const llama_token *tokens, int32_t count) {
    for (int32_t at = 0; at < count; at += n_batch_) {
        const int32_t n = std::min(n_batch_, count - at);
        llama_batch batch = llama_batch_init(n, 0, 1);
        for (int32_t i = 0; i < n; ++i) {
            batch.token[i] = tokens[at + i];
            batch.pos[i] = static_cast<llama_pos>(tokens_.size()) + i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = i + 1 == n && at + n == count;
        }
        batch.n_tokens = n;
        const int result = llama_decode(ctx_.get(), batch);
        llama_batch_free(batch);
        if (result != 0) return false;
        tokens_.insert(tokens_.end(), tokens + at, tokens + at + n);
    }
    return true;
}

std::vector<llama_token> DraftModel::propose(const std::vector<llama_token> &sequence, int count, float min_chain, std::vector<float> &confidence) {
    std::vector<llama_token> drafted;
    confidence.clear();
    if (count <= 0 || sequence.empty()) return drafted;
    const auto began = std::chrono::steady_clock::now();
    size_t common = 0;
    while (common < tokens_.size() && common < sequence.size() && tokens_[common] == sequence[common]) ++common;
    if (common == sequence.size()) --common;  // the last token must be decoded to have its logits
    if (!rollback(common)) { reset(); common = 0; ++resets_; }
    sync_rows_ = static_cast<int>(sequence.size() - common);
    if (!decode(sequence.data() + common, sync_rows_)) { reset(); return drafted; }
    sync_ms_ = since(began);
    const auto chain_start = std::chrono::steady_clock::now();
    float chain = 1.0f;
    for (int step = 0; step < count; ++step) {
        const float *logits = llama_get_logits_ith(ctx_.get(), -1);
        if (!logits) break;
        const float *top = std::max_element(logits, logits + n_vocab_);
        float sum = 0;
        for (int32_t v = 0; v < n_vocab_; ++v) if (logits[v] > *top - 12.0f) sum += std::exp(logits[v] - *top);
        const llama_token token = static_cast<llama_token>(top - logits);
        drafted.push_back(token);
        confidence.push_back(1.0f / sum);
        chain /= sum;
        if (step + 1 == count || chain < min_chain) break;
        snapshot();
        if (!decode(&token, 1)) { reset(); break; }
    }
    chain_ms_ = since(chain_start);
    return drafted;
}

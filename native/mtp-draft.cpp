#include "mtp-draft.hpp"
#include "llama-ext.h"
#include "llama-log.hpp"
#include "gguf.h"
#include <algorithm>
#include <cmath>

namespace {
constexpr size_t kRecentRows = 8;  // > max draft + 1: covers the row before any verification batch or replay
}

bool gguf_has_mtp_head(const std::string &path) {
    gguf_init_params params{true, nullptr};
    gguf_context *gguf = gguf_init_from_file(path.c_str(), params);
    if (!gguf) return false;
    bool found = false;
    const int64_t arch = gguf_find_key(gguf, "general.architecture");
    if (arch >= 0 && gguf_get_kv_type(gguf, arch) == GGUF_TYPE_STRING) {
        const int64_t blocks = gguf_find_key(gguf, (std::string(gguf_get_val_str(gguf, arch)) + ".block_count").c_str());
        if (blocks >= 0 && gguf_get_kv_type(gguf, blocks) == GGUF_TYPE_UINT32 && gguf_get_val_u32(gguf, blocks) > 0) {
            const std::string name = "blk." + std::to_string(gguf_get_val_u32(gguf, blocks) - 1) + ".nextn.eh_proj.weight";
            found = gguf_find_tensor(gguf, name.c_str()) >= 0;
        }
    }
    gguf_free(gguf);
    return found;
}

std::unique_ptr<MtpDraft> MtpDraft::create(llama_context *target, llama_context_params params) {
    if (!target) return nullptr;
    auto *model = const_cast<llama_model *>(llama_get_model(target));
    if (llama_model_n_layer_nextn(model) <= 0) return nullptr;
    params.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
    params.n_ctx = llama_n_ctx(target);
    params.n_batch = llama_n_batch(target);    // a mirrored target batch is never larger than this
    params.n_ubatch = llama_n_ubatch(target);
    params.n_rs_seq = 0;                       // the MTP context holds attention KV only (no recurrent state)
    params.n_outputs_max = 1;                  // drafting reads one row per step, mirroring reads none
    params.cb_eval = nullptr;                  // streamed weights never reach this path
    params.cb_eval_user_data = nullptr;
    params.ctx_other = target;
    llama_context *mtp = llama_init_from_model(model, params);
    if (!mtp) {
        record_native_log("mtp draft unavailable: context creation failed");
        return nullptr;
    }
    std::unique_ptr<MtpDraft> draft(new MtpDraft(target, mtp));
    attach_drafter(target, draft.get());
    record_native_log("mtp draft ready n_ctx=" + std::to_string(params.n_ctx));
    return draft;
}

MtpDraft::MtpDraft(llama_context *target, llama_context *mtp)
    : target_(target), mtp_(mtp, llama_free), batch_(llama_batch_ext_init(mtp)),
      n_embd_(static_cast<size_t>(llama_model_n_embd_out(llama_get_model(target)))),
      n_vocab_(llama_vocab_n_tokens(llama_model_get_vocab(llama_get_model(target)))), zero_(n_embd_, 0.0f) {
    llama_set_embeddings_nextn(target_, true, /*masked*/ false);  // h for every target row: the mirror needs them all
    llama_set_embeddings_nextn(mtp, true, /*masked*/ true);       // h of the drafted row: input of the next step
}

MtpDraft::~MtpDraft() {
    detach_drafter(target_, this);
    llama_set_embeddings_nextn(target_, false, false);
    llama_batch_ext_free(batch_);
}

const float *MtpDraft::hidden_at(llama_pos pos) const {
    for (auto it = recent_.rbegin(); it != recent_.rend(); ++it)
        if (it->first == pos) return it->second.data();
    return nullptr;
}

void MtpDraft::forget_from(llama_pos pos) {
    while (!recent_.empty() && recent_.back().first >= pos) recent_.pop_back();
}

void MtpDraft::decoded(const llama_batch &batch) {
    if (broken_ || batch.n_tokens <= 0) return;
    const llama_pos last = llama_memory_seq_pos_max(llama_get_memory(target_), 0);
    const llama_pos start = batch.pos ? batch.pos[0] : last - batch.n_tokens + 1;
    forget_from(start);
    const float *rows = llama_get_embeddings_nextn(target_);
    if (!batch.token || !rows || start < 0) {  // embeddings input or no hidden rows: the head keeps a gap here
        recent_.clear();
        return;
    }
    // Pair x_p with h_{p-1}: the first row takes the target's previous hidden state (zeros when unknown, as upstream).
    const float *known = hidden_at(start - 1);
    const std::vector<float> previous = known ? std::vector<float>(known, known + n_embd_) : zero_;
    llama_memory_seq_rm(llama_get_memory(mtp_.get()), 0, start, -1);
    llama_batch_ext_clear(batch_);
    bool ok = true;
    for (int32_t k = 0; ok && k < batch.n_tokens; ++k) {
        const int32_t idx = llama_batch_ext_add_token(batch_, 0, batch.token[k]);
        const llama_pos pos = start + k;
        const float *state = k == 0 ? previous.data() : rows + static_cast<size_t>(k - 1) * n_embd_;
        ok = idx >= 0 && llama_batch_ext_set_pos(batch_, idx, &pos) &&
             llama_batch_ext_set_embd_state(batch_, idx, {state, 1, n_embd_}) && llama_batch_ext_set_output_logits(batch_, idx, false);
    }
    if (!ok || llama_process(mtp_.get(), LLAMA_PROCESS_TYPE_DECODE, batch_) != 0) {
        broken_ = true;
        record_native_log("mtp draft disabled: mirror decode failed");
        return;
    }
    for (int32_t k = std::max<int32_t>(0, batch.n_tokens - static_cast<int32_t>(kRecentRows)); k < batch.n_tokens; ++k) {
        const float *row = rows + static_cast<size_t>(k) * n_embd_;
        recent_.emplace_back(start + k, std::vector<float>(row, row + n_embd_));
    }
    while (recent_.size() > kRecentRows) recent_.pop_front();
}

bool MtpDraft::run(llama_token token, llama_pos pos, const float *state, bool output) {
    llama_batch_ext_clear(batch_);
    const int32_t idx = llama_batch_ext_add_token(batch_, 0, token);
    return idx == 0 && llama_batch_ext_set_pos(batch_, idx, &pos) && llama_batch_ext_set_embd_state(batch_, idx, {state, 1, n_embd_}) &&
           llama_batch_ext_set_output_logits(batch_, idx, output) && llama_process(mtp_.get(), LLAMA_PROCESS_TYPE_DECODE, batch_) == 0;
}

std::vector<llama_token> MtpDraft::draft(llama_token last, int count) {
    std::vector<float> unused;
    return draft_gated(last, count, 0.0f, unused);
}

std::vector<llama_token> MtpDraft::draft_gated(llama_token last, int count, float min_chain, std::vector<float> &confidence) {
    std::vector<llama_token> drafted;
    confidence.clear();
    if (broken_ || count <= 0) return drafted;
    const llama_pos fed = llama_memory_seq_pos_max(llama_get_memory(target_), 0);
    const float *hidden = hidden_at(fed);
    if (!hidden) return drafted;
    llama_memory_seq_rm(llama_get_memory(mtp_.get()), 0, fed + 1, -1);  // drop earlier draft / rejected rows
    std::vector<float> state(hidden, hidden + n_embd_);
    llama_token token = last; float chain = 1.0f;
    for (int step = 0; step < count; ++step) {
        const float *logits = run(token, fed + 1 + step, state.data(), true) ? llama_get_logits_ith(mtp_.get(), 0) : nullptr;
        if (!logits) break;
        const float *top = std::max_element(logits, logits + n_vocab_);
        token = static_cast<llama_token>(top - logits);
        float sum = 0;
        for (int32_t v = 0; v < n_vocab_; ++v) if (logits[v] > *top - 12.0f) sum += std::exp(logits[v] - *top);  // tail < e^-12 each
        drafted.push_back(token);
        confidence.push_back(1.0f / sum);
        chain /= sum;
        if (step + 1 == count || chain < min_chain) break;
        const float *next = llama_get_embeddings_nextn_ith(mtp_.get(), 0);
        if (!next) break;
        state.assign(next, next + n_embd_);
    }
    return drafted;
}

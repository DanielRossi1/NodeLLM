#include "batch-engine.hpp"
#include <algorithm>
#include <stdexcept>

int LlamaRunner::vocab_size() { return llama_vocab_n_tokens(llama_model_get_vocab(llama_get_model(context_))); }

void LlamaRunner::copy_logits(int32_t row, float *destination) {
    const float *logits = llama_get_logits_ith(context_, row);
    if (!logits) throw std::runtime_error("Missing logits row");
    std::copy(logits, logits + vocab_size(), destination);
}

llama_token LlamaRunner::sample(llama_sampler *sampler, const float *logits, int vocab) {
    thread_local std::vector<llama_token_data> candidates;
    candidates.resize(static_cast<size_t>(vocab));
    for (llama_token id = 0; id < vocab; ++id) candidates[static_cast<size_t>(id)] = {id, logits[id], 0.0f};
    llama_token_data_array array{candidates.data(), candidates.size(), -1, false};
    llama_sampler_apply(sampler, &array);
    if (array.selected < 0 || array.selected >= static_cast<int64_t>(array.size)) throw std::runtime_error("Sampler selected no token");
    const llama_token token = array.data[array.selected].id;
    llama_sampler_accept(sampler, token);
    return token;
}

void apply_parallel_params(llama_context_params &params, int clients, int master_context, int slot_context) {
    if (clients < 2 || clients > BatchEngine::kMaximumClients || master_context < 1 || slot_context < 1 || slot_context > master_context)
        throw std::runtime_error("Invalid parallel lanes");
    params.n_seq_max = static_cast<uint32_t>(clients + 2); // master, clients and the pinned prefix
    params.kv_unified = true; // one buffer for all lanes, sized by their limits, instead of n_ctx / n_seq_max per lane
    params.n_ctx = static_cast<uint32_t>(master_context + (clients + 1) * slot_context); // the prefix lane reserves one lane's worth
    // Fused attention only: unfused attention sums over the unified KV cells, so a lane would round by where its cells sit
    // among the other lanes'; the fused kernel visits just the lane's own cells in order (row-invariant, docs/continuous-batching.md).
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    params.n_rs_seq = 0;      // speculative drafts (and their recurrent rollback) are off in parallel mode
    params.n_outputs_max = std::max<uint32_t>(params.n_outputs_max, static_cast<uint32_t>(clients + 1));
}

BatchEngine::BatchEngine(llama_context *context, int clients, int master_context, int slot_context)
    : context_(context), runner_(context), group_(runner_, static_cast<int>(llama_n_batch(context))),
      prefix_(context, clients + 1, slot_context, llama_model_n_swa(llama_get_model(context)) == 0), clients_(clients), master_context_(master_context), slot_context_(slot_context),
      busy_(static_cast<size_t>(clients) + 1, false) {
    if (llama_n_seq_max(context) < static_cast<uint32_t>(clients + 2)) throw std::runtime_error("Context has too few sequences");
    const llama_model *model = llama_get_model(context);
    truncatable_ = !llama_model_is_recurrent(model) && !llama_model_is_hybrid(model) && llama_model_n_swa(model) == 0;
}

int BatchEngine::acquire(bool master) {
    std::lock_guard<std::mutex> lock(lanes_mutex_);
    if (master) {
        if (busy_[0]) throw std::runtime_error("The master lane is busy");
        busy_[0] = true;
        return 0;
    }
    for (size_t seq = 1; seq < busy_.size(); ++seq)
        if (!busy_[seq]) { busy_[seq] = true; return static_cast<int>(seq); }
    throw std::runtime_error("No free parallel lane");
}

void BatchEngine::release(int seq, bool keep) {
    if (!keep) {
        group_.exclusive([&] { llama_memory_seq_rm(llama_get_memory(context_), seq, -1, -1); });
        if (seq == 0) { master_tokens_.clear(); master_owner_.clear(); }
    }
    std::lock_guard<std::mutex> lock(lanes_mutex_);
    busy_[static_cast<size_t>(seq)] = false;
}

size_t BatchEngine::reuse(int seq, const std::string &owner, const std::vector<llama_token> &prompt) {
    return group_.exclusive([&]() -> size_t {
        llama_memory_t memory = llama_get_memory(context_);
        size_t kept = 0;
        // Another user of the context (a thread benchmark clears it) leaves a sequence that no longer matches the record.
        const bool intact = llama_memory_seq_pos_max(memory, seq) + 1 == static_cast<llama_pos>(master_tokens_.size());
        if (seq == 0 && !owner.empty() && owner == master_owner_ && intact)
            kept = lane_reuse(master_tokens_, prompt, truncatable_);
        if (kept > 0 && kept < master_tokens_.size() && !llama_memory_seq_rm(memory, seq, static_cast<llama_pos>(kept), -1)) kept = 0;
        if (kept == 0) llama_memory_seq_rm(memory, seq, -1, -1);
        if (seq == 0) { master_tokens_.resize(kept); master_owner_ = owner; }
        return kept;
    });
}

void BatchEngine::fed(int seq, const llama_token *tokens, int count) {
    if (seq == 0) master_tokens_.insert(master_tokens_.end(), tokens, tokens + count);
}

int BatchEngine::active() const {
    std::lock_guard<std::mutex> lock(lanes_mutex_);
    return static_cast<int>(std::count(busy_.begin(), busy_.end(), true));
}

size_t BatchEngine::adopt_prefix(int seq, const std::vector<llama_token> &prompt) {
    return group_.exclusive([&] { return prefix_.adopt(seq, prompt); });
}

bool BatchEngine::capture_prefix(int seq, const std::vector<llama_token> &prompt, size_t boundary) {
    return group_.exclusive([&] { return prefix_.capture(seq, prompt, boundary); });
}

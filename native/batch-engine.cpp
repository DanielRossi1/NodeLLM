#include "batch-engine.hpp"
#include <algorithm>
#include <stdexcept>

void apply_parallel_params(llama_context_params &params, int clients, int master_context, int slot_context) {
    if (clients < 2 || clients > BatchEngine::kMaximumClients || master_context < 1 || slot_context < 1 || slot_context > master_context)
        throw std::runtime_error("Invalid parallel lanes");
    params.n_seq_max = static_cast<uint32_t>(clients + 1);
    params.kv_unified = true; // one buffer for all lanes, sized by their limits, instead of n_ctx / n_seq_max per lane
    params.n_ctx = static_cast<uint32_t>(master_context + clients * slot_context);
    params.n_rs_seq = 0;      // speculative drafts (and their recurrent rollback) are off in parallel mode
    params.n_outputs_max = std::max<uint32_t>(params.n_outputs_max, static_cast<uint32_t>(clients + 1));
}

BatchEngine::BatchEngine(llama_context *context, int clients, int master_context, int slot_context)
    : context_(context), runner_(context), group_(runner_, static_cast<int>(llama_n_batch(context))),
      clients_(clients), master_context_(master_context), slot_context_(slot_context),
      busy_(static_cast<size_t>(clients) + 1, false) {
    if (llama_n_seq_max(context) < static_cast<uint32_t>(clients + 1)) throw std::runtime_error("Context has too few sequences");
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

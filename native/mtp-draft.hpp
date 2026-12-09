#pragma once
// Draft source from the Multi-Token-Prediction (NextN) head of Qwen3.5-style models. The head is one extra decoder
// block with its own attention KV; it runs in a second llama_context of type LLAMA_CONTEXT_TYPE_MTP on the same model.
// Its input at position p is the pair (token x_p, target hidden state h_{p-1}), its output predicts x_{p+1}.
//  - Mirror: every target decode (decode_metered -> decoded()) is replayed into the MTP context with the target's
//    h rows shifted by one, so the head's KV covers the same history as the target.
//  - Draft: (last, h_P) at P+1 gives d0; (d0, h_mtp) at P+2 gives d1; ... greedy argmax of the MTP logits.
//  - Sync: both paths first cut the MTP KV from their start position, so draft rows and rejected verification rows
//    are dropped automatically after any target rollback; the target's hidden rows of the latest positions are kept
//    in a small window to pair with the first token of the next decode.
// Proposals only: the speculative decoder keeps a token only when the app's sampler draws it (exactness unchanged).
#include "context-drafter.hpp"
#include "mtp-draft-rows.hpp"
#include "llama.h"
#include <deque>
#include <memory>
#include <string>
#include <vector>

struct llama_batch_ext;

// True when the GGUF holds a NextN/MTP block (blk.<block_count-1>.nextn.eh_proj.weight). Reads only the header.
bool gguf_has_mtp_head(const std::string &path);

class MtpDraft final : public ContextDrafter {
public:
    // Precondition: the model was loaded with load_mtp = true from a file where gguf_has_mtp_head() holds (otherwise the
    // pinned graph asserts). `params` are the target context's parameters; the MTP variant is derived from them.
    // Binds itself to `target` (context-drafter.hpp) and turns on the target's NextN hidden output. nullptr on failure.
    static std::unique_ptr<MtpDraft> create(llama_context *target, llama_context_params params);
    ~MtpDraft() override;  // unbinds, turns the target's NextN output off, frees the MTP context
    MtpDraft(const MtpDraft &) = delete;
    MtpDraft &operator=(const MtpDraft &) = delete;

    const llama_context *target() const { return target_; }
    void decoded(const llama_batch &batch) override;
    std::vector<llama_token> draft(llama_token last, int count) override;
    float step_cost() const override { return step_cost_; }
    // Confidence of a token = softmax probability of the MTP head's argmax: cheap to compute and the chain product
    // tells when a further (costly: one lm_head read per step) MTP step is not worth it.
    std::vector<llama_token> draft_gated(llama_token last, int count, float min_chain, std::vector<float> &confidence) override;

private:
    MtpDraft(llama_context *target, llama_context *mtp);
    // Draft width of the target's model: the MTP head's truncated rows (llama_model_mtp_draft_rows), else the vocabulary.
    static MtpDraftWidth draft_width(const llama_context *target) {
        const llama_model *model = llama_get_model(target);
        return mtp_draft_width(llama_model_mtp_draft_rows(model), llama_vocab_n_tokens(llama_model_get_vocab(model)));
    }
    const float *hidden_at(llama_pos pos) const;  // target h row at `pos` from the recent window, nullptr if unknown
    void forget_from(llama_pos pos);
    bool run(llama_token token, llama_pos pos, const float *state, bool output);  // one single-row MTP decode

    llama_context *target_;
    std::unique_ptr<llama_context, decltype(&llama_free)> mtp_;
    llama_batch_ext *batch_;
    size_t n_embd_;
    int32_t n_vocab_;                 // draft argmax width (mtp_draft_width)
    float step_cost_;
    std::deque<std::pair<llama_pos, std::vector<float>>> recent_;
    std::vector<float> zero_;
    bool broken_ = false;  // a failed MTP decode disables drafting for this context (the target is never affected)
};

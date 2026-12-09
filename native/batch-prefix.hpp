#pragma once
// Shared pinned prefix lane of the parallel context (docs/continuous-batching.md): one extra sequence that holds the
// stable system prefix of the last request that had one, so every other request starting with the same tokens adopts
// it with llama_memory_seq_cp instead of prefilling it again. In the unified KV the copy is metadata only (the cells
// are shared); a recurrent state is shared as one cell and copied by the next decode of the adopting lane. Both calls
// must run between steps (BatchEngine runs them through BatchGroup::exclusive).
#include <llama.h>
#include <vector>

class SharedPrefix {
public:
    /** `seq` is the pinned sequence, `limit` the most tokens it may hold (the KV reserved for it), `allowed` false disables it. */
    SharedPrefix(llama_context *context, int seq, int limit, bool allowed) : context_(context), seq_(seq), limit_(limit), allowed_(allowed) {}

    /** Whether a prefix of `boundary` tokens could be pinned. */
    bool accepts(size_t boundary) const { return allowed_ && boundary > 0 && boundary <= static_cast<size_t>(limit_); }
    /** Tokens copied into the empty lane `seq` when `prompt` extends the pinned prefix (at least one token stays to decode); else 0. */
    size_t adopt(int seq, const std::vector<llama_token> &prompt);
    /** Pins the first `boundary` tokens of `prompt`, which lane `seq` holds exactly; false when the lane does not match. */
    bool capture(int seq, const std::vector<llama_token> &prompt, size_t boundary);
    size_t size() const { return tokens_.size(); }
    int sequence() const { return seq_; }

private:
    bool intact() const;
    void drop();
    llama_context *context_;
    const int seq_, limit_;
    const bool allowed_;
    std::vector<llama_token> tokens_;
};

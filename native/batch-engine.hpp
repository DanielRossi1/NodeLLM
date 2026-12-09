#pragma once
// Lanes of the parallel context (docs/continuous-batching.md). Sequence 0 is the master lane: it holds up to the
// loaded context and keeps the master's last sequence for the next request of the same owner. Sequences 1..clients
// are client lanes of slot_context tokens each, cleared after every request; sequence clients + 1 is the shared pinned
// prefix (batch-prefix.hpp). The KV buffer is unified, so its size is
// master_context + (clients + 1) * slot_context cells, and every lane's prompt + output is checked against its own limit,
// which keeps the sum of the lanes inside the buffer.
#include "batch-group.hpp"
#include "batch-prefix.hpp"
#include <llama.h>
#include <mutex>
#include <string>
#include <vector>

/** Parallel context: one sequence per lane, unified KV sized for every lane, one output row per lane, no draft rollback. */
void apply_parallel_params(llama_context_params &params, int clients, int master_context, int slot_context);

class LlamaRunner : public BatchRunner {
public:
    explicit LlamaRunner(llama_context *context) : context_(context) {}
    int decode(const llama_batch &batch) override { return llama_decode(context_, batch); }
    int vocab_size() override;
    void copy_logits(int32_t row, float *destination) override;
    /** llama_sampler_sample on a private copy of the row: the same candidates, apply and accept, no shared context state. */
    llama_token sample(llama_sampler *sampler, const float *logits, int vocab) override;
private:
    llama_context *context_;
};

class BatchEngine {
public:
    static constexpr int kMaximumClients = 4;
    BatchEngine(llama_context *context, int clients, int master_context, int slot_context);
    BatchEngine(const BatchEngine &) = delete;
    BatchEngine &operator=(const BatchEngine &) = delete;

    BatchGroup &group() { return group_; }
    llama_context *context() const { return context_; }
    int clients() const { return clients_; }
    int slot_context() const { return slot_context_; }
    /** Prompt + output limit of a lane. */
    int limit(int seq) const { return seq == 0 ? master_context_ : slot_context_; }
    /** Lane 0 for the master, else the first free client lane; throws when none is free (the scheduler admits no more). */
    int acquire(bool master);
    /** Frees the lane; its sequence is cleared unless `keep` (master lane after a normal finish with an owner). */
    void release(int seq, bool keep);
    /** Tokens of `prompt` already in the lane (master lane of the same owner only); everything after them is removed. */
    size_t reuse(int seq, const std::string &owner, const std::vector<llama_token> &prompt);
    /** Records tokens decoded into the lane, so the master lane knows what it keeps. */
    void fed(int seq, const llama_token *tokens, int count);
    int active() const;
    /** Pinned system prefix: tokens of `prompt` the empty lane `seq` now shares with it (0 when none). */
    size_t adopt_prefix(int seq, const std::vector<llama_token> &prompt);
    /** Pins the first `boundary` tokens of lane `seq`, which holds exactly those; false when not accepted. */
    bool capture_prefix(int seq, const std::vector<llama_token> &prompt, size_t boundary);
    bool prefix_accepts(size_t boundary) const { return prefix_.accepts(boundary); }
    size_t prefix_size() const { return prefix_.size(); }
    /** Prompt rendering and tokenization of the slots: the prompt controls are filled lazily on first use. */
    std::mutex prompt_mutex;

private:
    llama_context *context_;
    LlamaRunner runner_;
    BatchGroup group_;
    SharedPrefix prefix_;
    const int clients_, master_context_, slot_context_;
    bool truncatable_;
    mutable std::mutex lanes_mutex_;
    std::vector<bool> busy_;
    std::vector<llama_token> master_tokens_; // what sequence 0 holds; only the thread owning lane 0 touches it
    std::string master_owner_;
};

/** Ends a lane on every exit: the sequence stays only when keep is set by a normal finish. */
struct LaneLease {
    BatchEngine &batch;
    int seq;
    bool keep = false;
    LaneLease(BatchEngine &owner, bool master) : batch(owner), seq(owner.acquire(master)) {}
    ~LaneLease() { batch.release(seq, keep); }
    LaneLease(const LaneLease &) = delete;
    LaneLease &operator=(const LaneLease &) = delete;
};

/** A live slot of the group for the lifetime of this object (see BatchGroup::join). */
struct GroupMember {
    BatchGroup &group;
    int seq;
    GroupMember(BatchGroup &owner, int lane) : group(owner), seq(lane) { group.join(seq); }
    ~GroupMember() { group.leave(seq); }
    GroupMember(const GroupMember &) = delete;
    GroupMember &operator=(const GroupMember &) = delete;
};

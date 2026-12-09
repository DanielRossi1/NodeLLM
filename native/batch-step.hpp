#pragma once
// Pure planning of one continuous-batching step (docs/continuous-batching.md): which pending slot submissions share
// the next llama_decode, when the step may start, how large a prompt chunk is, and the aggregate step telemetry.
// No llama.cpp calls here, so the rules are tested on the host without a model (batch-step-tests.cpp).
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

/** One slot's request for the next step: `count` tokens of sequence `seq`, the master lane first. */
struct StepCandidate {
    int count = 0;       // tokens still to decode
    bool master = false;
    bool decode = false; // one token whose logits are sampled: a lane in its decode phase
    uint64_t order = 0;  // submission order; earlier first inside a lane
    bool atomic = false; // all rows are returned to the caller (a verify batch): never cut, not counted in the prefill budget
};

/** `count` tokens of candidate `index` ride the step (fewer than the candidate's count: a partial take of a prefill). */
struct StepTake {
    size_t index = 0;
    int count = 0;
};

/**
 * What the next step decodes. Decode candidates first (master first, then submission order), then prompt pieces in the
 * same order, while the token sum fits `n_batch`. When `prefill_budget` >= 0 and a decode lane rides the step, the
 * prompt pieces together take at most that many tokens and the last one is cut (partial take); otherwise a piece is
 * taken whole or skipped when it does not fit. An atomic piece is always whole. The first candidate in that order is always taken.
 */
inline std::vector<StepTake> plan_step(const std::vector<StepCandidate> &pending, int n_batch, int prefill_budget) {
    std::vector<size_t> order(pending.size());
    for (size_t i = 0; i < order.size(); ++i) order[i] = i;
    std::stable_sort(order.begin(), order.end(), [&](size_t a, size_t b) {
        if (pending[a].decode != pending[b].decode) return pending[a].decode;
        if (pending[a].master != pending[b].master) return pending[a].master;
        return pending[a].order < pending[b].order;
    });
    const bool limited = prefill_budget >= 0 && !order.empty() && pending[order.front()].decode;
    std::vector<StepTake> chosen;
    long total = 0, budget = limited ? prefill_budget : n_batch;
    for (const size_t index : order) {
        const auto &entry = pending[index];
        long take = entry.count;
        if (!entry.decode && !entry.atomic && limited) take = std::min(take, std::min<long>(budget, n_batch - total));
        if (take <= 0 || (!chosen.empty() && total + take > n_batch)) continue; // a smaller later piece may still fit
        chosen.push_back({index, static_cast<int>(take)});
        total += take;
        if (!entry.decode && !entry.atomic) budget -= take;
    }
    return chosen;
}

/**
 * A step starts when every live slot has a submission waiting, or when the oldest waiting submission has waited the
 * gather window: a slot that is busy elsewhere (emitting text, tokenizing) never holds the others for longer.
 */
inline bool gather_complete(size_t waiting, size_t members, long waited_us, long window_us) {
    return waiting > 0 && (waiting >= members || waited_us >= window_us);
}

/**
 * Prompt chunk of a slot: the whole logical batch when it is the only live slot (the single-request speed), else a
 * quarter of it (at least 32 tokens) so the decode steps of the other slots are not held behind a long prefill.
 */
inline int prefill_chunk(int n_batch, size_t members) {
    if (members <= 1) return n_batch;
    return std::max(std::min(32, n_batch), n_batch / 4);
}

/**
 * Tokens of a lane's kept sequence that a new prompt can reuse: the common prefix, at most prompt - 1 (one token is
 * decoded for the logits). Recurrent, hybrid and sliding-window caches cannot be cut back, so for them only a kept
 * sequence that the prompt extends as a whole is reused.
 */
template <class Token>
size_t lane_reuse(const std::vector<Token> &kept, const std::vector<Token> &prompt, bool truncatable) {
    size_t common = 0;
    while (common < kept.size() && common < prompt.size() && kept[common] == prompt[common]) ++common;
    if (!prompt.empty() && common >= prompt.size()) common = prompt.size() - 1;
    if (common < kept.size() && !truncatable) return 0;
    return common;
}

/** Rolling window over the last steps: aggregate sampled tokens per second while the batch engine was decoding. */
class StepMeter {
public:
    static constexpr size_t kWindow = 32;
    void record(int tokens, int outputs, double ms) {
        Entry &entry = ring_[next_ % kWindow];
        entry = {tokens, outputs, ms};
        ++next_;
        ++steps_;
        total_tokens_ += static_cast<uint64_t>(tokens);
        total_outputs_ += static_cast<uint64_t>(outputs);
        max_outputs_ = std::max(max_outputs_, outputs);
    }
    /** Sampled tokens per second over the window (all slots together); 0 before the first step. */
    double outputs_per_second() const {
        double ms = 0, outputs = 0;
        for (size_t i = 0; i < std::min<uint64_t>(next_, kWindow); ++i) { ms += ring_[i].ms; outputs += ring_[i].outputs; }
        return ms > 0 ? outputs * 1000.0 / ms : 0;
    }
    uint64_t steps() const { return steps_; }
    uint64_t total_tokens() const { return total_tokens_; }
    uint64_t total_outputs() const { return total_outputs_; }
    int max_outputs() const { return max_outputs_; }
private:
    struct Entry { int tokens = 0; int outputs = 0; double ms = 0; };
    std::array<Entry, kWindow> ring_{};
    uint64_t next_ = 0, steps_ = 0, total_tokens_ = 0, total_outputs_ = 0;
    int max_outputs_ = 0;
};

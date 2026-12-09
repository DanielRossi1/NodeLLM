#pragma once
// Relaxed verification of speculative drafts (plan 3.3). Exact keeps the sampler's own draw, so the output equals plain
// decoding. Balanced and Fast accept a draft token that the target row finds plausible enough, which can change the
// output: they are opt-in per request and their quality cost is measured (native/relaxed-verify-llama-tests.cpp).
// Pure arithmetic on one logits row: no llama symbols, host-testable.
#include <algorithm>
#include <cmath>
#include <cstdint>

enum class VerifyPolicy { Exact, Balanced, Fast };

struct JudgeLimits {
    float greedy_margin;  // temperature 0: accept while top logit - draft logit <= margin
    float epsilon;        // temperature > 0: typical-acceptance cap
    float alpha;          // temperature > 0: threshold = min(epsilon, alpha * exp(-entropy))
};

inline JudgeLimits judge_limits(VerifyPolicy policy) {
    if (policy == VerifyPolicy::Balanced) return {0.3f, 0.15f, 0.5f};
    if (policy == VerifyPolicy::Fast) return {0.7f, 0.09f, 0.3f};
    return {0.0f, 0.0f, 0.0f};
}

// True when `draft` is acceptable under `policy` for the row `logits` (count values) at `temperature`.
// NaN logits are never accepted and never used as the top. Exact always answers false: the sampler decides there.
inline bool judge_accepts(const float *logits, int32_t count, int32_t draft, float temperature, VerifyPolicy policy) {
    if (policy == VerifyPolicy::Exact || !logits || draft < 0 || draft >= count) return false;
    const float chosen = logits[draft];
    if (!(chosen == chosen)) return false;
    float top = -INFINITY;
    for (int32_t i = 0; i < count; ++i) if (logits[i] == logits[i] && logits[i] > top) top = logits[i];
    if (!std::isfinite(top)) return false;
    const JudgeLimits limits = judge_limits(policy);
    if (!(temperature > 0)) return top - chosen <= limits.greedy_margin;
    double mass = 0;
    for (int32_t i = 0; i < count; ++i) if (logits[i] == logits[i]) mass += std::exp((logits[i] - top) / temperature);
    double entropy = 0;
    for (int32_t i = 0; i < count; ++i) {
        if (!(logits[i] == logits[i])) continue;
        const double p = std::exp((logits[i] - top) / temperature) / mass;
        if (p > 0) entropy -= p * std::log(p);
    }
    const double probability = std::exp((chosen - top) / temperature) / mass;
    return probability >= std::min<double>(limits.epsilon, limits.alpha * std::exp(-entropy));
}

// Excess surprisal of `token` over the top token, in nats at temperature > 0: (top - logit) / T. The partition function
// cancels, so this is exact and cheap. Measurement helper: its average over relaxed accepts is the quality cost the plan
// budgets (<= 0.01 nats balanced, <= 0.03 fast).
inline double excess_surprisal(const float *logits, int32_t count, int32_t token, float temperature) {
    float top = -INFINITY;
    for (int32_t i = 0; i < count; ++i) if (logits[i] == logits[i] && logits[i] > top) top = logits[i];
    return static_cast<double>(top - logits[token]) / temperature;
}

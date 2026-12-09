#pragma once
// Greedy decoding without the ~3 MB llama_token_data copy of llama_sampler_sample: when the sampler is plain greedy
// (a bare greedy sampler, or a chain whose only member is greedy: no grammar, bias, penalties or DRY), the next token is
// the first maximum of the logits row, exactly as llama.cpp's strict `>` greedy scan from id 0 (ties and NaN included).
// Any other sampler, or a backend-sampled row, goes through llama_sampler_sample unchanged.
#include "llama.h"
#include <cstring>

// Reference semantics (llama.cpp greedy): best = 0; for i >= 1: if (x[i] > x[best]) best = i. A NaN is never greater and
// nothing is greater than a NaN, so the result is 0 when x[0] is NaN and otherwise the first index of the largest
// non-NaN value. The loop below computes exactly that with independent accumulators (no serial compare chain).
inline llama_token argmax_first(const float *logits, int count) {
    if (count <= 1 || !(logits[0] == logits[0])) return 0;
    constexpr int kLanes = 8;
    float best[kLanes];
    for (float &lane : best) lane = logits[0];
    int i = 0;
    for (; i + kLanes <= count; i += kLanes)
        for (int lane = 0; lane < kLanes; ++lane) best[lane] = logits[i + lane] > best[lane] ? logits[i + lane] : best[lane];
    for (; i < count; ++i) best[0] = logits[i] > best[0] ? logits[i] : best[0];
    float top = best[0];
    for (int lane = 1; lane < kLanes; ++lane) top = best[lane] > top ? best[lane] : top;
    int index = 0;
    while (!(logits[index] == top)) ++index;  // exists: top is one of the values
    return index;
}

inline bool is_plain_greedy(const llama_sampler *sampler) {
    const char *name = llama_sampler_name(sampler);
    if (std::strcmp(name, "chain") == 0) {  // llama_sampler_chain_n is only valid on a chain
        if (llama_sampler_chain_n(sampler) != 1) return false;
        name = llama_sampler_name(llama_sampler_chain_get(const_cast<llama_sampler *>(sampler), 0));
    }
    return std::strcmp(name, "greedy") == 0;
}

// Same token and sampler state as llama_sampler_sample(sampler, context, row).
inline llama_token sample_token(llama_sampler *sampler, llama_context *context, int32_t row) {
    if (!is_plain_greedy(sampler) || llama_get_sampled_token_ith(context, row) != LLAMA_TOKEN_NULL ||
        llama_get_sampled_probs_ith(context, row) || llama_get_sampled_logits_ith(context, row))
        return llama_sampler_sample(sampler, context, row);
    const float *logits = llama_get_logits_ith(context, row);
    if (!logits) return llama_sampler_sample(sampler, context, row);  // upstream reports the invalid row
    return argmax_first(logits, llama_vocab_n_tokens(llama_model_get_vocab(llama_get_model(context))));
}

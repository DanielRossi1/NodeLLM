// Helpers shared by the llama prefix snapshot host test: tiny-model contexts, logits and error reporting.
#pragma once
#include "llama.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <vector>

using ModelPtr = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using ContextPtr = std::unique_ptr<llama_context, decltype(&llama_free)>;

static void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}

static ContextPtr make_context(llama_model *model) {
    auto params = llama_context_default_params();
    params.n_ctx = 128; params.n_batch = 64; params.n_ubatch = 64; params.n_threads = 2; params.n_threads_batch = 2;
    return ContextPtr(llama_init_from_model(model, params), llama_free);
}

static std::vector<float> logits_of(llama_context *context, int32_t vocab) {
    const float *values = llama_get_logits_ith(context, -1);
    return std::vector<float>(values, values + vocab);
}

static double max_difference(const std::vector<float> &a, const std::vector<float> &b) {
    double worst = 0;
    for (size_t i = 0; i < a.size(); ++i) worst = std::max(worst, static_cast<double>(std::fabs(a[i] - b[i])));
    return worst;
}

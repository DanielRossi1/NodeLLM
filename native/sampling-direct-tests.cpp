// Direct greedy argmax (sampling-direct.hpp) must pick the token llama.cpp's greedy sampler picks, ties and NaN included.
#include "sampling-direct.hpp"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

namespace {
void expect(bool ok, const char *what) { if (!ok) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); } }

llama_token upstream(llama_sampler *greedy, const std::vector<float> &logits) {
    std::vector<llama_token_data> data(logits.size());
    for (size_t i = 0; i < logits.size(); ++i) data[i] = {static_cast<llama_token>(i), logits[i], 0.0f};
    llama_token_data_array array{data.data(), data.size(), -1, false};
    llama_sampler_apply(greedy, &array);
    return data[static_cast<size_t>(array.selected)].id;
}
}  // namespace

int main() {
    llama_sampler *greedy = llama_sampler_init_greedy();
    std::mt19937 rng(7);
    const std::vector<float> quantized = {0.0f, 0.5f, 1.0f, 1.5f};  // few distinct values: many ties
    for (int round = 0; round < 2000; ++round) {
        std::vector<float> logits(1 + rng() % 300);
        for (auto &v : logits) v = round % 3 == 0 ? quantized[rng() % quantized.size()] : static_cast<float>(rng() % 2001) / 100.0f - 10.0f;
        if (round % 7 == 0) logits[rng() % logits.size()] = std::nanf("");
        if (round % 17 == 0) logits[0] = std::nanf("");
        if (round % 19 == 0) logits[0] = -0.0f, logits[logits.size() - 1] = 0.0f;
        if (round % 11 == 0) logits[rng() % logits.size()] = -INFINITY;
        if (round % 13 == 0) logits[rng() % logits.size()] = INFINITY;
        expect(argmax_first(logits.data(), static_cast<int>(logits.size())) == upstream(greedy, logits), "argmax equals llama's greedy sampler, ties to the lowest id");
    }
    const std::vector<float> tie(1000, 1.0f);
    expect(argmax_first(tie.data(), 1000) == 0, "all equal: id 0");
    llama_sampler_free(greedy);

    auto chain = [] { return llama_sampler_chain_init(llama_sampler_chain_default_params()); };
    llama_sampler *bare = llama_sampler_init_greedy(), *only = chain(), *empty = chain(), *penalised = chain(), *dist = llama_sampler_init_dist(1), *temperature = chain();
    llama_sampler_chain_add(only, llama_sampler_init_greedy());
    llama_sampler_chain_add(penalised, llama_sampler_init_penalties(100, 64, 1.1f, 0, 0));
    llama_sampler_chain_add(penalised, llama_sampler_init_greedy());
    llama_sampler_chain_add(temperature, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(temperature, llama_sampler_init_dist(1));
    expect(is_plain_greedy(bare) && is_plain_greedy(only), "bare greedy and a one-member greedy chain are plain greedy");
    expect(!is_plain_greedy(empty) && !is_plain_greedy(penalised) && !is_plain_greedy(dist) && !is_plain_greedy(temperature),
           "chains with other members, empty chains and other samplers take the generic path");
    for (auto *s : {bare, only, empty, penalised, dist, temperature}) llama_sampler_free(s);

    std::vector<float> big(248320);  // timing of the saved work: argmax vs the llama_token_data copy path
    for (auto &v : big) v = static_cast<float>(rng() % 100000) / 1000.0f;
    llama_sampler *timing = llama_sampler_init_greedy();
    auto run = [&](auto &&fn) {
        const auto start = std::chrono::steady_clock::now();
        llama_token sink = 0;
        for (int i = 0; i < 50; ++i) { big[static_cast<size_t>(i)] += 1e-3f; sink ^= fn(); }
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count() / 50;
        return std::pair<double, llama_token>(ms, sink);
    };
    const auto direct = run([&] { return argmax_first(big.data(), static_cast<int>(big.size())); });
    const auto generic = run([&] { return upstream(timing, big); });
    llama_sampler_free(timing);
    std::printf("host per row at 248320 logits: direct argmax %.3f ms, token_data path %.3f ms (informational, x86; sinks %d %d)\n", direct.first, generic.first, direct.second, generic.second);
    std::puts("sampling direct checks passed");
}

// Host checks of the relaxed-verification judge (spec-judge.hpp): pure arithmetic, no model.
#include "spec-judge.hpp"
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace {
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}
}  // namespace

int main() {
    const std::vector<float> row = {0.0f, 2.0f, 1.9f, -1.0f};  // top = 1
    // Greedy margin: 2.0 - 1.9 = 0.1 passes Balanced (0.3) and Fast (0.7); 2.0 - (-1.0) = 3.0 fails both.
    expect(judge_accepts(row.data(), 4, 2, 0, VerifyPolicy::Balanced), "greedy: near-top token accepted by balanced");
    expect(judge_accepts(row.data(), 4, 2, 0, VerifyPolicy::Fast), "greedy: near-top token accepted by fast");
    expect(!judge_accepts(row.data(), 4, 3, 0, VerifyPolicy::Balanced), "greedy: far token rejected");
    expect(judge_accepts(row.data(), 4, 1, 0, VerifyPolicy::Fast), "greedy: the top token is always accepted");
    const std::vector<float> wide = {0.0f, 0.5f, 0.45f, 0.4f};  // top = 1, margin of index 0 = 0.5
    expect(!judge_accepts(wide.data(), 4, 0, 0, VerifyPolicy::Balanced), "greedy: margin 0.5 exceeds balanced 0.3");
    expect(judge_accepts(wide.data(), 4, 0, 0, VerifyPolicy::Fast), "greedy: margin 0.5 within fast 0.7");
    expect(!judge_accepts(row.data(), 4, 1, 0, VerifyPolicy::Exact), "exact policy never answers through the judge");
    // Typical acceptance at T = 1 over a uniform row of 4 tokens: p = 0.25, threshold = min(eps, alpha / 4).
    const std::vector<float> uniform(4, 1.0f);
    expect(judge_accepts(uniform.data(), 4, 2, 1, VerifyPolicy::Balanced), "sampled: 0.25 >= min(0.15, 0.125)");
    expect(judge_accepts(uniform.data(), 4, 2, 1, VerifyPolicy::Fast), "sampled: 0.25 >= min(0.09, 0.075)");
    // A peaked row: a tail token has p ~ e^-10 and is rejected; the top token is accepted.
    const std::vector<float> peaked = {10.0f, 5.0f, 0.0f, 0.0f};
    expect(!judge_accepts(peaked.data(), 4, 2, 1, VerifyPolicy::Balanced), "sampled: a tail token is rejected");
    expect(judge_accepts(peaked.data(), 4, 0, 1, VerifyPolicy::Balanced), "sampled: the top token is accepted");
    // Malformed input: NaN draft logit, NaN ignored as top, out-of-range ids, missing row.
    const std::vector<float> with_nan = {0.0f, NAN, 1.0f};
    expect(!judge_accepts(with_nan.data(), 3, 1, 0, VerifyPolicy::Fast), "NaN draft logit is rejected");
    expect(judge_accepts(with_nan.data(), 3, 2, 0, VerifyPolicy::Fast), "NaN is never the top: index 2 is the top");
    expect(!judge_accepts(row.data(), 4, 4, 0, VerifyPolicy::Balanced) && !judge_accepts(row.data(), 4, -1, 0, VerifyPolicy::Balanced),
           "ids outside the vocabulary are rejected");
    expect(!judge_accepts(nullptr, 4, 1, 0, VerifyPolicy::Balanced), "a missing row is rejected");
    // Excess surprisal: (top - logit) / T.
    expect(excess_surprisal(row.data(), 4, 1, 1.0f) == 0.0, "the top token has no excess surprisal");
    expect(std::abs(excess_surprisal(row.data(), 4, 2, 0.5f) - 0.2) < 1e-6, "excess surprisal scales with temperature");
    std::printf("spec judge checks passed\n");
    return 0;
}

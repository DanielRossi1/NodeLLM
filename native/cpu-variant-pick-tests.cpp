// Host test for the CPU variant tie-break. Build: g++ -std=c++17 -Wall -Wextra -Werror -I native native/cpu-variant-pick-tests.cpp
#include "cpu-variant-pick.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <utility>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

static std::string pick(std::vector<std::pair<std::string, int>> variants) {
    std::string best; int best_score = 0;
    for (const auto &[name, score] : variants)
        if (prefers_cpu_variant(score, name, best_score, best)) { best = name; best_score = score; }
    return best;
}

int main() {
    expect(pick({{"b", 5}, {"a", 9}, {"c", 7}}) == "a", "highest score wins");
    expect(pick({{"b", 0}, {"a", -1}}).empty(), "unusable and unloadable variants are never picked");
    std::vector<std::pair<std::string, int>> tied = {{"libggml-cpu-android_armv9.0_1.so", 40}, {"libggml-cpu-android_armv8.6_1.so", 40}, {"libggml-cpu-android_armv8.2_1.so", 30}};
    const std::string first = pick(tied);
    expect(first == "libggml-cpu-android_armv8.6_1.so", "equal scores resolve by library name");
    do { expect(pick(tied) == first, "the pick does not depend on the listing order"); } while (std::next_permutation(tied.begin(), tied.end()));
    std::puts("cpu variant pick tests passed");
    return 0;
}

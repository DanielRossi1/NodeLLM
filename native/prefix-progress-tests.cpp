// Host test: the warm-up chunk size matches the Kotlin scheduler (restores choose the longest saved prefix, see prefix-restore.hpp).
#include "prefix-progress.hpp"
#include <cstdio>
#include <cstdlib>

namespace {
void expect(bool condition, const char *what) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", what); std::exit(1); }
}
} // namespace

int main() {
    expect(kPrefixStepTokens == 1024, "the step matches PrefixWarmupSchedule.CHUNK_TOKENS");
    std::printf("Prefix progress checks passed: warm-up chunk size matches the scheduler\n");
    return 0;
}

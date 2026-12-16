// Host test: the thread tuner's benchmark never creates an inference context (tuning-context-guard.hpp).
#include "tuning-context-guard.hpp"
#include <cstdio>
#include <cstdlib>
#include <cstring>

static void expect(bool ok, const char *what) {
    if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); std::exit(1); }
}

int main() {
    const char *refused = bench_context_error(false);
    expect(refused != nullptr, "a benchmark without a context is refused");
    expect(std::strstr(refused, "context") != nullptr, "the refusal names the missing context");
    expect(bench_context_error(true) == nullptr, "a live context may run the benchmark");
    std::puts("tuning context guard tests passed");
    return 0;
}

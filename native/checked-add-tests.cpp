// Host test: checked_add_u64 accepts every sum that fits in uint64_t and refuses the ones that wrap.
#include "checked-add.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    constexpr uint64_t max = UINT64_MAX;
    uint64_t sum = 7;
    expect(checked_add_u64(0, 0, sum) && sum == 0, "zero plus zero");
    expect(checked_add_u64(max - 5, 5, sum) && sum == max, "largest sum that still fits");
    expect(checked_add_u64(max, 0, sum) && sum == max, "adding zero to the maximum");

    sum = 7;
    expect(!checked_add_u64(max, 1, sum), "one past the maximum wraps and is refused");
    expect(sum == 7, "refused sum leaves the output untouched");
    expect(!checked_add_u64(1ull << 63, 1ull << 63, sum), "two high-bit offsets wrap and are refused");
    expect(!checked_add_u64(max - 1, max, sum), "large offset plus a large size is refused");

    std::puts("checked add tests passed");
    return 0;
}

// Host check: measurement overrides default to the shipped behaviour and reject malformed values.
#include "test-knobs.hpp"
#include <cassert>
#include <cstdio>

int main() {
    unsetenv("NODELLM_TEST_POLL");
    assert(test_pool_poll(50) == 50);
    setenv("NODELLM_TEST_POLL", "0", 1);
    assert(test_pool_poll(50) == 0);
    setenv("NODELLM_TEST_POLL", "5x", 1);
    assert(test_pool_poll(50) == 50);
    setenv("NODELLM_TEST_POLL", "", 1);
    assert(test_pool_poll(7) == 7);
    std::puts("Test knob checks passed");
    return 0;
}

#pragma once
// Measurement-only overrides read from the process environment (instrumented runs set them with Os.setenv).
// Every default is the shipped behaviour; nothing here is reachable from the API, the UI or the presets.
#include <cstdlib>

/** Integer value of the environment variable `name`, or `fallback` when it is unset or not a whole number. */
inline int test_knob(const char *name, int fallback) {
    const char *text = std::getenv(name);
    if (!text || !*text) return fallback;
    char *end = nullptr;
    const long value = std::strtol(text, &end, 10);
    return *end == '\0' ? static_cast<int>(value) : fallback;
}

/** NODELLM_TEST_POLL=n sets the ggml threadpool poll level of the resident pool (default: ComputePool::poll_level). */
inline int test_pool_poll(int fallback) { return test_knob("NODELLM_TEST_POLL", fallback); }

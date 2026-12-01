#pragma once
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "sqlite-runtime.h"

#define OUT_CAPACITY 16384
#define ERR_CAPACITY 4096
extern char out_text[OUT_CAPACITY + 1], err_text[ERR_CAPACITY + 1];

static inline SqliteLimits default_limits(void) {
    SqliteLimits limits = {65536, 65536, 32u * 1024 * 1024, 2000};
    return limits;
}

static inline SqliteResult execute_with(const char *code, const char *input, const SqliteLimits *limits,
                                        size_t out_capacity) {
    SqliteResult result;
    memset(&result, 0, sizeof result);
    result.stdout_buffer = out_text;
    result.stdout_capacity = out_capacity;
    result.stderr_buffer = err_text;
    result.stderr_capacity = ERR_CAPACITY;
    if (nodellm_sqlite_run(code, strlen(code), input, input ? strlen(input) : 0, limits, &result) != NODELLM_SQLITE_OK) {
        fprintf(stderr, "run rejected the request: %s\n", code);
        exit(1);
    }
    out_text[result.stdout_length] = 0;
    err_text[result.stderr_length] = 0;
    return result;
}

static inline SqliteResult execute(const char *code, const char *input) {
    SqliteLimits limits = default_limits();
    return execute_with(code, input, &limits, OUT_CAPACITY);
}

static inline void expect(int condition, const char *name) {
    if (!condition) {
        fprintf(stderr, "FAILED: %s\nstdout:\n%s\nstderr:\n%s\n", name, out_text, err_text);
        exit(1);
    }
}

static inline long long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

void run_policy_checks(void);
void run_limit_checks(void);

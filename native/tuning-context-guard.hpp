#pragma once

// Pure guard for the thread tuner's benchmark (tuning-jni.cpp). The tuner never allocates an inference context: the first
// generation does, and a benchmark on an engine without one is refused before any memory is taken. Returns the error
// message, or nullptr when the benchmark may run.
inline const char *bench_context_error(bool has_context) {
    return has_context ? nullptr : "Benchmark needs an inference context created by generation";
}

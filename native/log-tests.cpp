// Host test for the llama/ggml log filter and ring: build with -I <llama>/ggml/include (see tools/check.sh).
#include "abort-signal.hpp"
#include "log-filter.hpp"
#include "log-ring.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

int main() {
    using log_filter::classify;
    // Load lines used by the buffer summary are kept; generic INFO is not.
    expect(classify(GGML_LOG_LEVEL_INFO, "load_tensors:   CPU_REPACK model buffer size =   450.00 MiB\n").keep, "buffer line kept");
    expect(classify(GGML_LOG_LEVEL_INFO, "load_backend: loaded CPU backend from libggml-cpu-android_armv8.2_2.so\n").keep, "backend line kept");
    expect(classify(GGML_LOG_LEVEL_INFO, "llama_two_pass_head_prepare: two-pass head q2_K in CPU, 167.0 MiB, 1024 candidates\n").keep, "two-pass head line kept");
    expect(!classify(GGML_LOG_LEVEL_INFO, "llama_context: sampler chain built\n").keep, "generic INFO dropped");
    expect(!classify(GGML_LOG_LEVEL_DEBUG, "n_batch debug detail\n").keep, "DEBUG always dropped");
    expect(!classify(GGML_LOG_LEVEL_CONT, "continuation of n_batch\n").keep, "CONT always dropped");
    expect(classify(GGML_LOG_LEVEL_WARN, "something odd happened\n").keep, "WARN kept");
    expect(classify(GGML_LOG_LEVEL_ERROR, "failed\n").keep, "ERROR kept");
    expect(!classify(GGML_LOG_LEVEL_WARN, nullptr).keep, "null text dropped");

    // The abort echo of a graph a cancel stopped is INFO, never a warning; without a cancel it stays an error.
    const char *echo = "failed to compute graph, compute status: 1\n";
    AbortSignal::graph_stopped.store(false);
    expect(classify(GGML_LOG_LEVEL_ERROR, echo).keep && !classify(GGML_LOG_LEVEL_ERROR, echo).benign, "abort echo without a cancel stays an error");
    AbortSignal::graph_stopped.store(true);
    auto benignEcho = classify(GGML_LOG_LEVEL_ERROR, "graph_compute_async failed with error 1\n");
    expect(benignEcho.keep && benignEcho.benign && benignEcho.text.find("not an error") != std::string::npos, "abort echo after a cancel is info");
    expect(benignEcho.text.find("error 1") != std::string::npos, "info keeps the original status");
    auto decodeEcho = classify(GGML_LOG_LEVEL_ERROR, "failed to decode, ret = 2\n");
    expect(decodeEcho.benign, "decode abort echo after a cancel is info");
    expect(!classify(GGML_LOG_LEVEL_ERROR, "failed to decode, ret = -1\n").benign, "a real decode error stays an error after a cancel");
    expect(!classify(GGML_LOG_LEVEL_ERROR, "failed to allocate graph\n").benign, "other errors stay errors after a cancel");
    AbortSignal::graph_stopped.store(false);

    // Trailing newlines removed, control and non-ASCII bytes replaced, tabs become spaces, length bounded.
    auto cleaned = classify(GGML_LOG_LEVEL_WARN, "warn\tline \xC3\xA8 \x01 end  \n");
    expect(cleaned.text == "warn line ?? ? end", "sanitized text");
    auto longLine = classify(GGML_LOG_LEVEL_ERROR, std::string(1000, 'x').c_str());
    expect(longLine.text.size() == log_filter::kMaxLineBytes, "bounded length");

    // Ring keeps only the newest lines and can be cleared without residue.
    LogRing ring(3);
    for (int index = 0; index < 5; ++index) ring.push("line " + std::to_string(index));
    auto lines = ring.snapshot();
    expect(lines.size() == 3 && lines.front() == "line 2" && lines.back() == "line 4", "ring keeps newest three");
    ring.clear();
    expect(ring.snapshot().empty(), "ring clear");
    std::puts("llama log filter and ring passed: load lines kept, generic INFO/DEBUG/CONT dropped, sanitized and bounded");
    return 0;
}

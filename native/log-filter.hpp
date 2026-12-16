#pragma once
// Decides which llama.cpp/ggml log lines are kept for diagnostics and logcat. Pure C++ (host-tested in log-tests.cpp).
#include "abort-signal.hpp"
#include <ggml.h>
#include <string>

namespace log_filter {

/** Longest line kept; llama load lines are shorter, so longer text is only a warning or an unexpected message. */
constexpr size_t kMaxLineBytes = 240;

struct Decision {
    bool keep;
    std::string text;  // sanitized, bounded, printable ASCII only
    bool benign = false;  // kept as INFO: a graph that a cancel stopped, reported by llama at ERROR
};

/** Load-time information worth showing; everything else at INFO (and all DEBUG/CONT lines) is dropped. */
inline bool informative(const std::string &text) {
    static const char *const needles[] = {"buffer size", "n_batch", "n_ubatch", "n_ctx", "n_threads", "backend", "mmap", "repack", "KV", "two-pass"};
    for (const char *needle : needles)
        if (text.find(needle) != std::string::npos) return true;
    return false;
}

/** Stops at the first line break; replaces anything outside printable ASCII so NewStringUTF and logcat get plain text. */
inline std::string sanitize(const std::string &raw) {
    std::string text;
    for (unsigned char byte : raw) {
        if (text.size() == kMaxLineBytes || byte == '\n' || byte == '\r') break;
        if (byte == '\t') text.push_back(' ');
        else text.push_back(byte >= 0x20 && byte < 0x7F ? static_cast<char>(byte) : '?');
    }
    while (!text.empty() && text.back() == ' ') text.pop_back();
    return text;
}

/** llama.cpp logs an ERROR for each graph an abort callback stopped: ggml status ABORTED (1) and llama_decode/encode returning 2. */
inline bool abort_echo(const std::string &text) {
    static const char *const echoes[] = {"compute status: 1", "graph_compute_async failed with error 1", "failed to decode, ret = 2",
                                         "failed to encode, ret = 2"};
    for (const char *echo : echoes)
        if (text.find(echo) != std::string::npos) return true;
    return false;
}

/** WARN and ERROR are always kept, except a cancel's own abort echo, which is kept at INFO; INFO only when informative; DEBUG and CONT never. */
inline Decision classify(ggml_log_level level, const char *raw) {
    if (!raw) return {false, ""};
    const std::string original(raw);
    const bool severe = level == GGML_LOG_LEVEL_WARN || level == GGML_LOG_LEVEL_ERROR;
    if (severe && AbortSignal::graph_stopped.load(std::memory_order_relaxed) && abort_echo(original))
        return {true, "Graph stopped by a cancel request (not an error): " + sanitize(original), true};
    const bool keep = severe || (level == GGML_LOG_LEVEL_INFO && informative(original));
    return {keep, keep ? sanitize(original) : std::string()};
}

}  // namespace log_filter

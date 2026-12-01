#pragma once
// Routes llama.cpp and ggml logs into a bounded ring (diagnostics) and, on Android, into logcat.
#include <string>
#include <vector>

/** Idempotent: installs the llama and ggml callbacks once. Must run before the backends are loaded. */
void install_llama_log();
/** Forgets earlier lines, so a load reports only its own buffers. */
void clear_llama_log();
/** Adds a native line (load decision) to the retained ring and to logcat; never throws. */
void record_native_log(const std::string &line);
/** Retained lines, oldest first; each is printable ASCII and at most log_filter::kMaxLineBytes long. */
std::vector<std::string> llama_log_lines();

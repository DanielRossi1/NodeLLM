// Captures llama/ggml log lines (incl. memory/offload info) into Results.
#pragma once
#include "results.hpp"

namespace prof {
void install_log_capture(Results * r, bool passthrough_stderr);
}

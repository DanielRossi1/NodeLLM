#include "llama_log.hpp"

#include <cstdio>
#include <mutex>

#include "ggml.h"
#include "llama.h"

namespace prof {

namespace {
struct LogState { Results * r; bool pass; std::mutex mu; std::string cur; };
LogState g;

void flush_line() {
    if (g.cur.empty()) return;
    if (g.r->log_lines.size() < 2000) g.r->log_lines.push_back(g.cur);
    g.cur.clear();
}

void on_log(ggml_log_level level, const char * text, void *) {
    std::lock_guard<std::mutex> lk(g.mu);
    if (g.pass || level == GGML_LOG_LEVEL_WARN || level == GGML_LOG_LEVEL_ERROR) { std::fputs(text, stderr); }
    for (const char * p = text; *p; ++p) {
        if (*p == '\n') flush_line();
        else g.cur += *p;
    }
}
}  // namespace

void install_log_capture(Results * r, bool passthrough_stderr) {
    g.r = r;
    g.pass = passthrough_stderr;
    llama_log_set(on_log, nullptr);
}

}  // namespace prof

// Host test: the load mode names and the decision line that logcat and the runtime diagnostics show.
#include "load-mode.hpp"
#include <cstdio>
#include <cstdlib>
#include <string>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "load-mode test failed: %s\n", message); std::exit(1); }
}

int main() {
    expect(std::string(load_mode_name(LoadMode::ExpertMap)) == "EXPERT_MAP", "expert mapping name");
    expect(std::string(load_mode_name(LoadMode::PlainMmap)) == "PLAIN_MMAP", "plain mmap name");
    expect(std::string(load_mode_name(LoadMode::Unknown)) == "UNKNOWN", "unknown name");
    const std::string line = load_decision_line(LoadMode::ExpertMap, 2041ull << 20, 302ull << 20, 3760ull << 20, 0, 0);
    expect(line == "load mode=EXPERT_MAP budget=2041MiB resident=302MiB mapped_experts=3760MiB ring=0x0MiB", line.c_str());
    const std::string streamed = load_decision_line(LoadMode::BlockStream, 1024ull << 20, 512ull << 20, 0, 3, 256ull << 20);
    expect(streamed == "load mode=BLOCK_STREAM budget=1024MiB resident=512MiB mapped_experts=0MiB ring=3x256MiB", streamed.c_str());
    expect(load_request_line(LoadMode::Resident, false, true) == "load request: mode=RESIDENT use_mmap=0 mmap_prefetch=1", "anonymous resident");
    expect(load_request_line(LoadMode::PlainMmap, true, false) == "load request: mode=PLAIN_MMAP use_mmap=1 mmap_prefetch=0", "streamed mapping");
    std::puts("load mode checks passed");
    return 0;
}

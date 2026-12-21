// Pure unit check of the dynamic encoder-window rule. Run by tools/build-stt.sh host.
#include "audio_ctx.h"
#include <cstdio>
#include <cstdlib>

#define CHECK(cond) do { if (!(cond)) { std::fprintf(stderr, "FAILED: %s (line %d)\n", #cond, __LINE__); std::exit(1); } } while (0)
using stt_window::dynamicAudioCtx;

int main() {
    // 3 s = 150 positions; margin 64 gives 214; above a floor of 128.
    CHECK(dynamicAudioCtx(48000, 64, 128) == 214);
    // Rounds up: one sample past 3 s needs one more position.
    CHECK(dynamicAudioCtx(48001, 0, 0) == 151);
    CHECK(dynamicAudioCtx(48000, 0, 0) == 150);
    // Floor: a 0.2 s clip still gets the minimum.
    CHECK(dynamicAudioCtx(3200, 32, 256) == 256);
    // Ceiling: 30 s and longer, or a big margin, gives the full window; never above 1500.
    CHECK(dynamicAudioCtx(16000 * 30, 0, 0) == 1500);
    CHECK(dynamicAudioCtx(16000 * 120, 64, 128) == 1500);
    CHECK(dynamicAudioCtx(16000 * 29, 100, 128) == 1500);
    // A floor above the window clamps to the window; negative parameters count as zero.
    CHECK(dynamicAudioCtx(16000, 0, 4000) == 1500);
    CHECK(dynamicAudioCtx(16000, -50, -9) == 50);
    // Monotonic in length.
    int last = 0;
    for (size_t s = 0; s <= 16000 * 31; s += 777) { const int c = dynamicAudioCtx(s, 64, 128); CHECK(c >= last); last = c; }
    std::puts("audio_ctx_test passed");
    return 0;
}

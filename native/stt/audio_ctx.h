// Pure sizing rule for the whisper encoder window (header only, no whisper dependency, unit tested by audio_ctx_test.cpp).
// whisper encodes 1500 positions of 20 ms (a 30 s window) by default; a short clip wastes most of that work. The window is cut
// to the clip: ceil(seconds * 50) + margin, never below a floor and never above the model's full window.
#ifndef NODELLM_STT_AUDIO_CTX_H
#define NODELLM_STT_AUDIO_CTX_H
#include <cstddef>
#include <cstdint>

namespace stt_window {
constexpr int kFullAudioCtx = 1500;              // positions in whisper's 30 s window
constexpr int64_t kSamplesPerPosition = 320;     // 20 ms at 16 kHz

// Positions needed for [samples] of 16 kHz audio plus [margin], clamped to [minCtx, kFullAudioCtx]. Negative margin or floor
// values count as 0, and a floor above the full window still yields the full window.
inline int dynamicAudioCtx(size_t samples, int margin, int minCtx) {
    const int64_t positions = (static_cast<int64_t>(samples) + kSamplesPerPosition - 1) / kSamplesPerPosition;
    int64_t ctx = positions + (margin > 0 ? margin : 0);
    const int64_t floor = minCtx > 0 ? minCtx : 0;
    if (ctx < floor) ctx = floor;
    if (ctx > kFullAudioCtx) ctx = kFullAudioCtx;
    return static_cast<int>(ctx);
}
}
#endif

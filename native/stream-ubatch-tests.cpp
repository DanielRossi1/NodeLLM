// Host test: the streamed micro-batch choice has a 512 floor, respects the context, is monotonic and handles both
// flash-attention paths.
#include "stream-ubatch.hpp"
#include <cstdio>
#include <cstdlib>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "stream-ubatch test failed: %s\n", message); std::exit(1); }
}

int main() {
    constexpr uint64_t mib = 1ull << 20;
    // Per token, E=2048 H=16 C=4096: 120*E + 4*H*C = 507904 without flash attention, 245760 with it.
    expect(activation_bytes_per_token(2048, 16, 4096, false) == 507904, "per-token bytes without flash attention");
    expect(activation_bytes_per_token(2048, 16, 4096, true) == 245760, "per-token bytes with flash attention drops KQ");
    // Without flash attention: a 512 MiB allowance gives 1056 at 4K, but at 16K the KQ row leaves 414 -> floor 512.
    expect(choose_streamed_ubatch(2048, 16, 4096, false, 512 * mib, kAutomaticStreamingBatch) == 1056, "4K, no flash, 512 MiB");
    expect(choose_streamed_ubatch(2048, 16, 16384, false, 512 * mib, kAutomaticStreamingBatch) == 512, "16K, no flash: 512 floor");
    expect(choose_streamed_ubatch(2048, 16, 16384, false, 1024 * mib, kAutomaticStreamingBatch) == 800, "16K, no flash, 1 GiB: 829 -> 800");
    // With flash attention the KQ term is gone: 512 MiB covers 2184 tokens, capped at 2048.
    expect(choose_streamed_ubatch(2048, 16, 16384, true, 512 * mib, kAutomaticStreamingBatch) == 2048, "16K, flash: cap 2048");
    expect(choose_streamed_ubatch(2048, 16, 4096, true, 512 * mib, kAutomaticStreamingBatch) == 2048, "4K, flash: cap 2048");
    expect(choose_streamed_ubatch(1024, 8, 2048, false, 512 * mib, kAutomaticStreamingBatch) == 2048, "small model hits the cap");
    // Floor and context clamp: a tiny allowance still gives 512; a context below 512 caps the result.
    expect(choose_streamed_ubatch(2048, 16, 4096, false, 0, kAutomaticStreamingBatch) == 512, "no allowance keeps 512");
    expect(choose_streamed_ubatch(2048, 16, 100, false, 512 * mib, kAutomaticStreamingBatch) == 100, "context below 512 clamps");

    // Monotonic in the allowance; always in [min(512, C), min(2048, C)]; multiple of 32 unless it is the context.
    for (bool flash : {false, true}) {
        for (uint32_t context : {64u, 100u, 4096u, 16384u, 32768u}) {
            uint32_t previous = 0;
            for (uint64_t allowance = 0; allowance <= 2048 * mib; allowance += 8 * mib) {
                const uint32_t ubatch = choose_streamed_ubatch(2048, 16, context, flash, allowance, kAutomaticStreamingBatch);
                expect(ubatch >= previous, "ubatch is monotonic in the allowance");
                expect(ubatch >= std::min(kAutomaticStreamingBatch, context) && ubatch <= std::min(kMaximumUbatch, context),
                       "ubatch is bounded by the floor, the context and the cap");
                expect(ubatch % kUbatchAlignment == 0 || ubatch == context, "ubatch is aligned unless it is the context");
                previous = ubatch;
            }
        }
    }
    // Unknown dimensions keep the caller's fallback.
    expect(choose_streamed_ubatch(0, 16, 4096, false, 512 * mib, kAutomaticStreamingBatch) == kAutomaticStreamingBatch, "unknown width");
    expect(choose_streamed_ubatch(2048, 0, 4096, false, 512 * mib, 256) == 256, "unknown heads");
    expect(choose_streamed_ubatch(2048, 16, 0, true, 512 * mib, 256) == 256, "unknown context");
    std::puts("stream ubatch checks passed");
    return 0;
}

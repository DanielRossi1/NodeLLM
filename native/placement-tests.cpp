// Host test of the dense placement policy with the SM-A528B numbers measured in build/x10/placement/REPORT.txt:
// Qwen3.5-4B Q4_K_M (2.73 GB) reads 5.8 tokens/s from the page cache against 0.9 with the block ring; Qwen3-4B Q8_0 (4.28 GB) the
// opposite, 0.12 against 0.27, because its working set does not fit. MiB figures are MemAvailable before the load.
#include "placement.hpp"
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <string>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "placement test failed: %s\n", message); std::exit(1); }
}

static constexpr uint64_t kMiB = 1ull << 20, kGiB = 1ull << 30;

static bool page_cache(const std::vector<NamedRange> &tensors, uint64_t room, int placement) { return dense_page_cache_plan(tensors, room, placement).page_cache; }
static std::vector<NamedRange> dense(uint64_t bytes) { return {{"token_embd.weight", 0, bytes / 4}, {"blk.0.ffn_up.weight", bytes / 4, bytes - bytes / 4}}; }
static std::vector<NamedRange> mixture(uint64_t bytes) { return {{"token_embd.weight", 0, bytes / 4}, {"blk.0.ffn_up_exps.weight", bytes / 4, bytes - bytes / 4}}; }

/** native/placement-vectors.txt is also read by core PageCachePlanChecks: both implementations must give the same table. */
static void check_vectors(const char *path) {
    std::ifstream file(path);
    expect(static_cast<bool>(file), "placement-vectors.txt is readable from the repository root");
    int cases = 0;
    for (std::string line; std::getline(file, line);) {
        if (line.empty() || line[0] == '#') continue;
        std::istringstream in(line);
        std::string tag, kind;
        in >> tag >> kind;
        if (tag == "const") {
            uint64_t value = 0; in >> value;
            expect((kind == "credit" && value == kPageCacheCreditBytes) || (kind == "ring_margin" && value == kBlockRingMarginBytes) ||
                   (kind == "mixture_margin" && value == 512ull << 20), "shared constant matches the native one");
        } else if (tag == "margin") {
            uint64_t value = 0; in >> value;
            expect(ring_margin(kind == "mixture" ? mixture(kGiB) : dense(kGiB), 512ull << 20) == value, "ring margin per model kind");
        } else if (tag == "case") {
            uint64_t weight = 0, room = 0; int placement = 0, repeats = 0, expect_page_cache = 0, expect_populate = 0;
            in >> weight >> room >> placement >> repeats >> expect_page_cache >> expect_populate;
            const auto plan = dense_page_cache_plan(kind == "mixture" ? mixture(weight) : dense(weight), room, placement, repeats != 0);
            expect(plan.page_cache == (expect_page_cache != 0) && plan.populate == (expect_populate != 0), line.c_str());
            ++cases;
        }
    }
    expect(cases >= 100, "the vector table is not empty");
}

int main(int argc, char **argv) {
    check_vectors(argc > 1 ? argv[1] : "native/placement-vectors.txt");
    const uint64_t reserve = 971 * kMiB; // what the app sends for Qwen3.5-4B: KV of the 8192 working window plus the runtime margin
    const uint64_t q4 = 2604 * kMiB, q8 = 4082 * kMiB;
    const auto room = [&](uint64_t available_mib) { return page_cache_room(available_mib * kMiB, reserve); };
    expect(room(3600) == 3600 * kMiB - reserve, "room is MemAvailable minus the reserve");
    expect(page_cache_room(std::nullopt, reserve) == 0 && page_cache_room(reserve, reserve) == 0, "unknown or exhausted RAM leaves no room");
    // Phone (non-compressible ballast): 3615 and 3333 MiB free ran from the page cache at 5.8 and 2.2 tokens/s (ring 0.8-1.2); 3143, 2915 and 2705 MiB thrashed (0.2-0.6).
    for (const uint64_t free_mib : {3750, 3615, 3400, 3333}) expect(page_cache(dense(q4), room(free_mib), kPlacementAuto), "4B Q4_K_M is mapped from the page cache");
    for (const uint64_t free_mib : {3318, 3143, 2915, 2705, 2400}) expect(!page_cache(dense(q4), room(free_mib), kPlacementAuto), "a working set that does not fit keeps the block ring");
    expect(!page_cache(dense(q8), room(3510), kPlacementAuto), "4B Q8_0 with 3510 MiB free thrashed (0.12 against 0.27 tokens/s): block ring");
    expect(page_cache(dense(1 * kGiB), room(2200), kPlacementAuto), "1 GB with 2.2 GB free");
    expect(page_cache(dense(q4), q4 - kPageCacheCreditBytes, kPlacementAuto) && !page_cache(dense(q4), q4 - kPageCacheCreditBytes - 1, kPlacementAuto), "the credit is the boundary");
    expect(!page_cache(mixture(q4), room(8000), kPlacementAuto), "mixtures keep expert mapping, never this path");
    expect(!page_cache(mixture(q4), room(8000), kPlacementPageCache), "even a forced mapping leaves mixtures to the expert plan");
    expect(page_cache(dense(q8), room(3600), kPlacementPageCache), "forced page cache");
    expect(!page_cache(dense(q4), room(8000), kPlacementBlockRing), "forced block ring");
    expect(dense_page_cache_plan(dense(q4), room(3600), kPlacementAuto).populate, "a mapping that fits is read ahead at load (no cold start of 4 KiB faults)");
    expect(!dense_page_cache_plan(dense(q4), room(3600), kPlacementPageCache).populate && dense_page_cache_plan(dense(q8), room(3600), kPlacementPageCachePrefetch).populate, "forced variants");
    expect(!dense_page_cache_plan(dense(q8), room(3600), kPlacementAuto).populate, "block streaming never reads the mapping ahead");
    // Looped graphs (nanbeige): the ring cannot serve a block that runs twice per token, so even a working set that does not fit maps the file.
    const auto looped = [&](uint64_t free_mib, int placement) { return dense_page_cache_plan(dense(q4), room(free_mib), placement, true); };
    expect(looped(3750, kPlacementAuto).page_cache && looped(3750, kPlacementAuto).populate, "looped, fits: mapped and read ahead");
    expect(looped(2400, kPlacementAuto).page_cache && !looped(2400, kPlacementAuto).populate, "looped, does not fit: still mapped, no read ahead");
    expect(looped(8000, kPlacementBlockRing).page_cache, "a forced block ring is refused for a looped graph");
    expect(!dense_page_cache_plan(mixture(q4), room(8000), kPlacementAuto, true).page_cache, "looped mixtures keep the expert plan");
    std::puts("placement checks passed");
    return 0;
}

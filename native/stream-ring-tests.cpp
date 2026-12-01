// Host test for the streaming ring: slot ownership, prefetch order, aborted sweeps, failures and shutdown.
// The loader fills a slot with the layer number; the simulated compute checks the slot holds its layer for the whole
// block. Build: g++ -std=c++17 -Wall -Wextra -Werror -pthread -I native native/stream-ring-tests.cpp native/stream-ring.cpp
#include "stream-ring.hpp"
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>
#include <vector>

static void expect(bool condition, const char *message) {
    if (!condition) { std::fprintf(stderr, "FAILED: %s\n", message); std::exit(1); }
}

/** Loader that records every load; slot contents are the loaded layer, so a stale slot is detectable. */
struct FakeModel {
    std::vector<int> slots;
    std::atomic<uint64_t> loads{0};
    int fail_layer = -1;
    uint64_t bytes_per_layer = 1000;
    StreamRing::Loader loader() {
        return [this](int layer, size_t slot) {
            if (layer == fail_layer) throw std::runtime_error("device read error");
            slots[slot] = layer;
            loads++;
            return bytes_per_layer;
        };
    }
};

/** One sweep over all blocks: each streamed block must find its layer in its slot at begin and after its marker. */
static void sweep(StreamRing &ring, FakeModel &model, const std::vector<bool> &streamed, size_t slot_count) {
    for (int layer = 0; layer < static_cast<int>(streamed.size()); ++layer) {
        ring.block_begin(layer);
        const size_t slot = static_cast<size_t>(layer) % slot_count;
        if (streamed[static_cast<size_t>(layer)]) expect(model.slots[slot] == layer, "slot holds its block at begin");
        ring.block_end(layer);
        if (streamed[static_cast<size_t>(layer)]) expect(model.slots[slot] == layer, "slot kept until the next block ends");
    }
}

static void check_sweeps(size_t slot_count, const std::vector<bool> &streamed, int passes) {
    FakeModel model;
    model.slots.assign(slot_count, -1);
    StreamRing ring(slot_count, streamed, model.loader());
    for (int pass = 0; pass < passes; ++pass) sweep(ring, model, streamed, slot_count);
    const StreamStats stats = ring.stats();
    uint64_t streamed_blocks = 0;
    for (bool value : streamed) streamed_blocks += value ? 1 : 0;
    expect(stats.passes == static_cast<uint64_t>(passes), "every sweep is counted");
    expect(stats.reads >= streamed_blocks * passes && stats.reads <= streamed_blocks * passes + slot_count,
        "each streamed block is loaded once per sweep (plus at most one ring of read-ahead)");
    expect(stats.bytes_read == stats.reads * model.bytes_per_layer, "bytes follow the loader's counts");
}

static void check_abort_and_restart() {
    FakeModel model;
    model.slots.assign(3, -1);
    const std::vector<bool> streamed = {true, true, false, true};
    StreamRing ring(3, streamed, model.loader());
    sweep(ring, model, streamed, 3);
    ring.block_begin(0); // a graph aborted after block 0 began: block 1 was never computed
    ring.block_end(0);
    ring.block_begin(1);
    sweep(ring, model, streamed, 3); // a new sweep starts at block 0 while stale requests may be queued
    expect(ring.stats().passes >= 1, "restart keeps counting sweeps");
}

/** A read failure is reported once; later sweeps recover once the read succeeds (transient device errors). */
static void check_loader_failure() {
    FakeModel model;
    model.slots.assign(2, -1);
    model.fail_layer = 2;
    const std::vector<bool> streamed = {true, true, true};
    StreamRing ring(2, streamed, model.loader());
    ring.block_begin(0);
    ring.block_end(0);
    ring.block_begin(1);
    ring.block_end(1);
    bool threw = false;
    try {
        ring.block_begin(2);
    } catch (const std::runtime_error &error) {
        threw = std::string(error.what()).find("device read error") != std::string::npos;
    }
    expect(threw, "a failed read surfaces at the block that needs it");
    // The failure was reported once: the device recovered, so the next sweep starts clean and reads every block again.
    model.fail_layer = -1;
    sweep(ring, model, streamed, 2);
    expect(ring.stats().passes >= 1, "a sweep after a reported read failure completes");
    // A second failure is reported again, and it still does not poison the ring for later sweeps.
    model.fail_layer = 1;
    bool second = false;
    try { ring.block_begin(0); ring.block_end(0); ring.block_begin(1); } catch (const std::runtime_error &) { second = true; }
    expect(second, "a new failure is reported at the block that needs it");
    model.fail_layer = -1;
    sweep(ring, model, streamed, 2);
}

static void check_shutdown_mid_sweep() {
    FakeModel model;
    model.slots.assign(3, -1);
    const std::vector<bool> streamed = {true, true, true, true, true};
    {
        StreamRing ring(3, streamed, model.loader());
        ring.block_begin(0);
    } // destroyed with reads queued and in flight: must join without hanging
    expect(true, "destruction mid-sweep joins the reader");
}

static void check_argument_rules() {
    bool rejected = false;
    try { StreamRing ring(1, {true}, [](int, size_t) { return uint64_t{0}; }); } catch (const std::invalid_argument &) { rejected = true; }
    expect(rejected, "single-slot ring rejected");
    bool out_of_range = false;
    FakeModel model;
    model.slots.assign(2, -1);
    StreamRing ring(2, {true, true}, model.loader());
    try { ring.block_begin(2); } catch (const std::out_of_range &) { out_of_range = true; }
    expect(out_of_range, "block index beyond the model is rejected");
}

int main() {
    check_sweeps(2, {true, true, true}, 50);
    check_sweeps(3, {false, true, true, true, false}, 50);
    check_sweeps(3, {true, false, true, false, true, true, true}, 40);
    check_sweeps(4, {true, true, true, true, true, true}, 30);
    check_sweeps(3, {false, false, false}, 5);
    check_abort_and_restart();
    check_loader_failure();
    check_shutdown_mid_sweep();
    check_argument_rules();
    std::puts("streaming ring tests passed");
    return 0;
}

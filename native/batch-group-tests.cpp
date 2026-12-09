// Host tests of the step rendezvous (batch-group.cpp) with a fake runner: no model, real threads.
// Prefill chunking, verify batches and failures are in batch-group-prefill-tests.cpp.
#include "batch-group-fake.hpp"
#include <cstdlib>

int main() {
    { // Three live slots, five decode steps each: every step holds all three, and each gets its own row.
        FakeRunner runner;
        BatchGroup group(runner, 256, 1000000);
        std::vector<std::thread> slots;
        for (int seq = 1; seq <= 3; ++seq) group.join();
        for (int seq = 1; seq <= 3; ++seq) slots.emplace_back([&, seq] {
            for (llama_pos pos = 10; pos < 15; ++pos) {
                const llama_token token = 7;
                const llama_token sampled = group.submit(seq, pos, &token, 1, fake_sampler(), false);
                check(sampled == seq * 1000 + pos, "own row sampled");
            }
            group.leave();
        });
        for (auto &slot : slots) slot.join();
        check(runner.decodes == 5, "five steps for three slots");
        check(group.telemetry().steps == 5 && group.telemetry().outputs == 15 && group.telemetry().max_outputs == 3, "telemetry");
    }
    { // A member busy elsewhere does not hold the others longer than the gather window.
        FakeRunner runner;
        BatchGroup group(runner, 256, 5000);
        group.join(); group.join();
        const llama_token token = 3;
        const auto start = std::chrono::steady_clock::now();
        check(group.submit(1, 0, &token, 1, fake_sampler(), false) == 1000, "lone submission decoded");
        check(std::chrono::steady_clock::now() - start < std::chrono::seconds(1), "window bounds the wait");
        group.leave(); group.leave();
    }
    { // Packing under n_batch: the master's prompt chunk goes first, a client chunk that does not fit waits a step.
        FakeRunner runner;
        BatchGroup group(runner, 8, 1000000);
        group.join(); group.join(); group.join();
        std::vector<llama_token> chunk(6, 1), master_chunk(6, 2);
        std::atomic<bool> client_done{false};
        std::thread client([&] { group.submit(2, 0, chunk.data(), 6, nullptr, false); client_done = true; group.leave(); });
        std::thread master([&] { check(group.submit(0, 0, master_chunk.data(), 6, fake_sampler(), true) == 5, "master row"); group.leave(); });
        const llama_token one = 9;
        check(group.submit(1, 4, &one, 1, fake_sampler(), false) == 1004, "decode row with the master chunk");
        group.leave();
        client.join(); master.join();
        check(client_done && runner.decodes == 2 && runner.largest == 7, "6 + 1 then 6: two steps of at most 8 tokens");
    }
    { // Sampling runs on the slots' own threads, outside the group lock: three 20 ms samples overlap instead of adding up.
        FakeRunner runner;
        runner.sample_us = 20000;
        BatchGroup group(runner, 256, 1000000);
        for (int seq = 1; seq <= 3; ++seq) group.join(seq);
        const auto start = std::chrono::steady_clock::now();
        std::vector<std::thread> slots;
        for (int seq = 1; seq <= 3; ++seq) slots.emplace_back([&, seq] {
            const llama_token token = 5;
            for (llama_pos pos = 0; pos < 5; ++pos) group.submit(seq, pos, &token, 1, fake_sampler(), false);
            group.leave(seq);
        });
        for (auto &slot : slots) slot.join();
        const long ms = static_cast<long>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count());
        check(ms < 250, "parallel sampling: 5 steps of 3 slots well under the serial 310 ms");
    }
    if (failures) return EXIT_FAILURE;
    std::puts("batch group checks passed");
    return EXIT_SUCCESS;
}

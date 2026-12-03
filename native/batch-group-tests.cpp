// Host tests of the step rendezvous (batch-group.cpp) with a fake runner: no model, real threads.
#include "batch-group.hpp"
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <thread>

static std::atomic<int> failures{0};
static void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

/** Records every decode; "samples" seq * 1000 + position of the row, so each slot can see it got its own row. */
class FakeRunner : public BatchRunner {
public:
    int status = 0;
    std::atomic<int> decodes{0}, largest{0};
    std::vector<llama_seq_id> last_seqs;
    std::vector<llama_pos> last_pos;
    int decode(const llama_batch &batch) override {
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
        ++decodes;
        largest = std::max(largest.load(), batch.n_tokens);
        last_seqs.clear(); last_pos.clear();
        for (int i = 0; i < batch.n_tokens; ++i) { last_seqs.push_back(batch.seq_id[i][0]); last_pos.push_back(batch.pos[i]); }
        return status;
    }
    llama_token sample(llama_sampler *, int32_t row) override { return last_seqs[row] * 1000 + last_pos[row]; }
};

static llama_sampler *fake_sampler() { static int dummy; return reinterpret_cast<llama_sampler *>(&dummy); }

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
    { // A failed decode fails every slot of that step; the group stays usable.
        FakeRunner runner;
        runner.status = 1;
        BatchGroup group(runner, 16, 1000);
        const llama_token token = 1;
        bool threw = false;
        try { group.submit(1, 0, &token, 1, fake_sampler(), false); } catch (const std::runtime_error &) { threw = true; }
        check(threw, "decode failure reported");
        runner.status = 0;
        check(group.submit(1, 0, &token, 1, fake_sampler(), false) == 1000, "next step works");
        check(group.exclusive([] { return 42; }) == 42, "exclusive between steps");
        bool invalid = false;
        try { std::vector<llama_token> big(17, 1); group.submit(1, 0, big.data(), 17, nullptr, false); } catch (const std::runtime_error &) { invalid = true; }
        check(invalid, "submission above n_batch refused");
    }
    if (failures) return EXIT_FAILURE;
    std::puts("batch group checks passed");
    return EXIT_SUCCESS;
}

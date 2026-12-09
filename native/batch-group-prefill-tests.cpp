// Host tests of the step rendezvous: prompt pieces riding decode steps, verify batches and failures (fake runner).
#include "batch-group-fake.hpp"
#include <cstdlib>

int main() {
    { // A prompt piece rides decode steps in budget-sized parts that cover every token once, in order, and decode never starves.
        FakeRunner runner;
        runner.sleep_us = 1000; runner.per_token_us = 100;
        BatchGroup group(runner, 256, 1000000);
        group.set_latency_budget(true); // this block tests the budget cuts (default off)
        group.join(1); group.join(2);
        std::vector<llama_token> warm(64, 4), prompt(192);
        for (size_t i = 0; i < prompt.size(); ++i) prompt[i] = static_cast<llama_token>(1000 + i);
        group.submit(2, 0, warm.data(), 64, nullptr, false); // learns the per-token prefill time
        for (llama_pos pos = 0; pos < 6; ++pos) { const llama_token t = 3; group.submit(1, pos, &t, 1, fake_sampler(), false); } // learns T0[1]
        const size_t before = runner.fed.size();
        std::atomic<bool> prefilled{false};
        std::thread prefill([&] { group.submit(2, 64, prompt.data(), 192, fake_sampler(), false); prefilled = true; group.leave(2); });
        int decode_steps = 0;
        for (llama_pos pos = 6; !prefilled && pos < 200; ++pos, ++decode_steps) { const llama_token t = 3; group.submit(1, pos, &t, 1, fake_sampler(), false); }
        prefill.join();
        group.leave(1);
        std::vector<llama_pos> positions;
        for (size_t i = before; i < runner.fed.size(); ++i) if (runner.fed[i].first == 2) positions.push_back(runner.fed[i].second);
        bool in_order = positions.size() == 192;
        for (size_t i = 0; in_order && i < positions.size(); ++i) in_order = positions[i] == static_cast<llama_pos>(64 + i);
        check(in_order, "partial takes cover positions 64..255 once, in order");
        check(decode_steps >= 4 && runner.largest < 192 + 1, "the piece was cut into several steps shared with decode tokens");
    }
    { // submit_rows: a verify batch is never split, returns every row, and shares a step with another lane's decode token.
        FakeRunner runner;
        BatchGroup group(runner, 8, 1000000);
        group.join(1); group.join(2);
        std::vector<llama_token> verify{10, 11, 12, 13};
        std::vector<float> rows(4 * 4);
        std::thread other([&] { const llama_token t = 2; check(group.submit(2, 7, &t, 1, fake_sampler(), false) == 2007, "decode row beside a verify batch"); group.leave(2); });
        group.submit_rows(1, 20, verify.data(), 4, rows.data(), false);
        other.join();
        for (int k = 0; k < 4; ++k) check(rows[static_cast<size_t>(k) * 4] == static_cast<float>(1000 + 20 + k), "verify row k belongs to position 20 + k");
        check(runner.decodes == 1 && runner.largest == 5, "one step: four verify rows and one decode token");
        bool invalid = false;
        try { std::vector<llama_token> big(9, 1); std::vector<float> out(9 * 4); group.submit_rows(1, 0, big.data(), 9, out.data(), false); } catch (const std::runtime_error &) { invalid = true; }
        check(invalid, "verify batch above n_batch refused");
        group.leave(1);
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
    std::puts("batch group prefill checks passed");
    return EXIT_SUCCESS;
}

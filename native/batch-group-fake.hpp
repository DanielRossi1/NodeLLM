#pragma once
// Shared fixtures of the step-rendezvous host tests (batch-group-tests.cpp, batch-group-prefill-tests.cpp):
// a fake runner that records decodes and a failure counter. No model is loaded.
#include "batch-group.hpp"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <stdexcept>
#include <thread>
#include <utility>
#include <vector>

inline std::atomic<int> failures{0};
inline void check(bool condition, const char *name) {
    if (!condition) { std::fprintf(stderr, "FAIL %s\n", name); ++failures; }
}

/** Records every decode; "samples" seq * 1000 + position of the row, so each slot can see it got its own row. */
class FakeRunner : public BatchRunner {
public:
    int status = 0;
    long sleep_us = 2000, per_token_us = 0, sample_us = 0;
    std::atomic<int> decodes{0}, largest{0};
    std::vector<std::pair<llama_seq_id, llama_pos>> fed; // every decoded (sequence, position), in order
    std::vector<llama_seq_id> last_seqs;
    std::vector<llama_pos> last_pos;
    std::vector<llama_token> decoded_tokens;
    int decode(const llama_batch &batch) override {
        std::this_thread::sleep_for(std::chrono::microseconds(sleep_us + per_token_us * batch.n_tokens));
        ++decodes;
        largest = std::max(largest.load(), batch.n_tokens);
        last_seqs.clear(); last_pos.clear();
        decoded_tokens.insert(decoded_tokens.end(), batch.token, batch.token + batch.n_tokens);
        for (int i = 0; i < batch.n_tokens; ++i) { last_seqs.push_back(batch.seq_id[i][0]); last_pos.push_back(batch.pos[i]); fed.push_back({batch.seq_id[i][0], batch.pos[i]}); }
        return status;
    }
    int vocab_size() override { return 4; }
    void copy_logits(int32_t row, float *destination) override {
        destination[0] = static_cast<float>(last_seqs[row] * 1000 + last_pos[row]);
        for (int i = 1; i < 4; ++i) destination[i] = static_cast<float>(row);
    }
    llama_token sample(llama_sampler *, const float *logits, int) override {
        if (sample_us) std::this_thread::sleep_for(std::chrono::microseconds(sample_us));
        return static_cast<llama_token>(logits[0]); }
};

inline llama_sampler *fake_sampler() { static int dummy; return reinterpret_cast<llama_sampler *>(&dummy); }

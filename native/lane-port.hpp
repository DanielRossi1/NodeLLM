#pragma once
// DecodePort of one parallel lane (decode-port.hpp): batches go through BatchGroup::submit_rows, which returns every row
// of the batch in the port's own buffer, and sampling reads that buffer on the lane's thread.
#include "batch-group.hpp"
#include "decode-port.hpp"
#include <vector>

class LanePort : public DecodePort {
public:
    LanePort(BatchGroup &group, int seq, bool master) : group_(group), seq_(seq), master_(master) {}
    int sequence() const { return seq_; }
    int decode(const llama_batch &batch) override {
        const int count = batch.n_tokens;
        if (count < 1 || count > group_.n_batch()) return -1;
        for (int i = 0; i < count; ++i)
            if (batch.seq_id[i][0] != seq_ || batch.pos[i] != batch.pos[0] + i) return -1; // one lane, consecutive positions
        rows_.resize(static_cast<size_t>(count) * static_cast<size_t>(group_.vocab_size()));
        try { group_.submit_rows(seq_, batch.pos[0], batch.token, count, rows_.data(), master_); } catch (...) { return -1; }
        return 0;
    }
    llama_token sample(llama_sampler *sampler, int32_t row) override {
        return group_.sample_row(sampler, rows_.data() + static_cast<size_t>(row) * static_cast<size_t>(group_.vocab_size()));
    }
    void between_steps(const std::function<void()> &action) override { group_.exclusive([&] { action(); return 0; }); }

private:
    BatchGroup &group_;
    const int seq_;
    const bool master_;
    std::vector<float> rows_;
};

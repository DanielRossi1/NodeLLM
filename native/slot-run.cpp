#include "slot-run.hpp"
#include "reasoning-budget.hpp"
#include "loop-guard.hpp"
#include "token-span-guard.hpp"
#include "token-piece.hpp"
#include "llama-log.hpp"
#include <algorithm>
#include <chrono>
#include <cstring>
#include <stdexcept>

using SlotClock = std::chrono::steady_clock;

static int elapsed_ms(SlotClock::time_point since) {
    return static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(SlotClock::now() - since).count());
}

SlotResult run_slot(BatchEngine &batch, const llama_vocab *vocab, const SlotRequest &request,
                    const std::function<Sampler(bool)> &sampler_for, SlotSink &sink) {
    const auto &tokens = request.tokens;
    const int size = static_cast<int>(tokens.size());
    const int maximum_tokens = request.maximum_tokens;
    if (maximum_tokens < 1 || maximum_tokens > 32767) throw std::runtime_error("Invalid sampling parameters");
    LaneLease lane(batch, request.master);
    if (size < 1 || size + maximum_tokens > batch.limit(lane.seq)) throw std::runtime_error("Prompt and output exceed context budget");
    SlotResult result;
    result.prompt_tokens = size; result.seq = lane.seq;
    ReasoningBudget reasoning(request.prompt, request.reasoning_budget);
    auto sampler = sampler_for(reasoning.inside());
    if (!sampler) throw std::runtime_error("Sampler unavailable");
    auto &group = batch.group();
    size_t offset = batch.reuse(lane.seq, request.owner, tokens);
    if (offset == 0) {
        offset = batch.adopt_prefix(lane.seq, tokens);
        batch.fed(lane.seq, tokens.data(), static_cast<int>(offset)); // the master lane records what it now holds
    }
    result.reused_tokens = static_cast<int>(offset);
    bool pinning = request.prefix_boundary > offset && batch.prefix_accepts(request.prefix_boundary) && request.prefix_boundary < tokens.size();
    GroupMember member(group, lane.seq);
    const auto prefill_start = SlotClock::now();
    SlotClock::time_point decode_start{};
    auto done = [&]() -> SlotResult {
        if (decode_start != SlotClock::time_point{}) result.decode_ms = elapsed_ms(decode_start);
        record_native_log("slot seq=" + std::to_string(result.seq) + " prompt=" + std::to_string(size) + " reused=" +
            std::to_string(result.reused_tokens) + " completion=" + std::to_string(result.completion_tokens) + " reason=" +
            std::to_string(result.reason) + " prefill_ms=" + std::to_string(result.prefill_ms) + " decode_ms=" + std::to_string(result.decode_ms));
        return result;
    };
    // The master lane keeps its sequence only after a normal finish with an owner, as the single path keeps its cache.
    auto finish = [&](int reason) { result.reason = reason; lane.keep = lane.seq == 0 && !request.owner.empty(); return done(); };
    auto decode = [&](llama_pos pos, const llama_token *data, int count, bool sample) {
        const llama_token next = group.submit(lane.seq, pos, data, count, sample ? sampler.get() : nullptr, request.master);
        batch.fed(lane.seq, data, count);
        return next;
    };
    llama_token next = LLAMA_TOKEN_NULL;
    while (offset < tokens.size()) {
        if (sink.cancelled()) return done();
        int count = std::min(group.chunk(), size - static_cast<int>(offset));
        if (pinning) count = std::min(count, static_cast<int>(request.prefix_boundary - offset)); // stop exactly at the boundary
        const bool last = offset + static_cast<size_t>(count) == tokens.size();
        next = decode(static_cast<llama_pos>(offset), tokens.data() + offset, count, last);
        offset += static_cast<size_t>(count);
        if (pinning && offset == request.prefix_boundary) { batch.capture_prefix(lane.seq, tokens, offset); pinning = false; }
    }
    decode_start = SlotClock::now();
    result.prefill_ms = static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(decode_start - prefill_start).count());
    TokenPiece piece(vocab);
    LoopGuard loop; TokenSpanGuard spans;
    bool closing_due = false;
    llama_pos pos = size;
    for (int generated = 0; generated < maximum_tokens; ++generated) {
        if (sink.cancelled()) return done();
        const llama_token token = next;
        if (llama_vocab_is_eog(vocab, token)) return finish(0);
        piece.decode(token);
        if (!sink.emit(piece.data(), piece.size())) return done();
        ++result.completion_tokens;
        if (reasoning.inside()) ++result.reasoning_tokens;
        const bool spent = reasoning.observe(piece.data(), piece.size());
        const bool looping = request.reasoning_budget > 0 && (loop.observe(piece.data(), piece.size()) | spans.observe(token));
        if (looping && !reasoning.inside()) return finish(3); // repetition = 3
        if (generated + 1 >= maximum_tokens) break;           // the last token is not decoded, as in the single path
        closing_due = (closing_due || spent || looping) && reasoning.inside();
        std::vector<llama_token> closing;
        if (closing_due && !reasoning.defer()) {
            closing_due = false;
            closing = reasoning.closing_tokens(vocab);
            if (!ReasoningBudget::closing_fits(generated, maximum_tokens, closing.size())) closing.clear();
        }
        next = decode(pos++, &token, 1, closing.empty());
        if (closing.empty()) continue;
        // Budget spent or a loop inside <think>: close it in the lane and in the sampler history, then let the model answer.
        reasoning.close(); loop.reset(); spans.reset();
        if (!sink.emit(ReasoningBudget::closing, std::strlen(ReasoningBudget::closing))) return done();
        for (const auto value : closing) llama_sampler_accept(sampler.get(), value);
        next = decode(pos, closing.data(), static_cast<int>(closing.size()), true);
        pos += static_cast<llama_pos>(closing.size());
        generated += static_cast<int>(closing.size()); result.completion_tokens += static_cast<int>(closing.size());
    }
    return finish(1);
}

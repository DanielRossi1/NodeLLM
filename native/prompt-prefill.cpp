#include "prompt-prefill.hpp"
#include "decode-meter.hpp"
#include "engine-mtp.hpp"
#include "step-checkpoint-engine.hpp"
#include "prompt-batch.hpp"
#include "prefix-snapshot-save.hpp"
#include <stdexcept>
#include <utility>
#include <vector>

PrefillPass prefill_prompt(Engine &engine, llama_context *context, const std::vector<llama_token> &tokens, size_t reused, size_t end,
                           size_t chunk, const PrefixPlan &prefix, const StepRequest &step, const std::function<bool()> &cancelled) {
    ensure_mtp_draft(engine, context); // before any prompt decode, so the MTP head sees the whole history
    PromptBatch batches;  // logits only on the final prompt token, and never in a warm-up
    auto decode = [&](size_t offset, size_t count) {
        const bool last = !step.prefill_only && offset + count == tokens.size();
        if (decode_metered(context, engine.streamed.get(), batches.view(const_cast<llama_token *>(tokens.data() + offset), count, last)))
            throw std::runtime_error("Prompt decode failed");
        engine.cache.tokens.insert(engine.cache.tokens.end(), tokens.begin() + static_cast<std::ptrdiff_t>(offset),
                                   tokens.begin() + static_cast<std::ptrdiff_t>(offset + count));
    };
    // Free RAM is checked before every chunk: a lazily filled KV cache grows with the prompt (kv-growth-guard.hpp).
    KvGrowthGuard growth(kv_bytes_per_token(context));
    const auto stoppable = [&] { return cancelled() || !growth.allows(chunk); };
    bool prefix_saved = true; // a skipped save (low memory) is reported to the caller, see PrefillPass::prefix_skipped
    const auto settled = [&](PrefillPass pass) { pass.low_memory = growth.stopped(); pass.prefix_skipped = !prefix_saved; return pass; };
    auto save = [&](size_t offset) { if (!save_prefix(engine, context, step.owner, tokens, offset)) prefix_saved = false; };
    // The checkpoint is taken where the stable system prefix (if captured now) is already behind it; at the end of the prompt
    // the whole prompt is prefilled first and the state is kept before the answer is decoded.
    const size_t step_at = step_checkpoint_boundary(engine, step, tokens, reused);
    const size_t turn_at = turn_checkpoint_boundary(engine, step, tokens, reused);
    const auto stops = plan_checkpoint_stops(turn_at, step_at, reused, end, prefix.boundary, prefix.capture);
    // Ascending segments: up to the turn checkpoint (before the tail of the latest request), up to the step checkpoint, then the rest.
    enum class Keep { Nothing, Turn, Step };
    std::vector<std::pair<size_t, Keep>> segments;
    if (stops.turn) segments.emplace_back(stops.turn, Keep::Turn);
    if (stops.step) segments.emplace_back(stops.step, Keep::Step);
    segments.emplace_back(end, Keep::Nothing);
    size_t position = reused;
    PrefillPass pass{reused, false};
    for (const auto &[stop, keep] : segments) {
        const bool head = position == reused; // the stable prefix, when captured now, ends inside the first segment (checkpoint_stop)
        pass = settled(run_prefill_batches(position, stop, head ? prefix.boundary : 0, head && prefix.capture, chunk, stoppable, decode, save));
        if (pass.cancelled) return pass;
        if (keep == Keep::Turn) save_turn_checkpoint(engine, context, step.owner, tokens, stop, reused);
        if (keep == Keep::Step) save_step_checkpoint(engine, context, step.owner, tokens, stop, reused);
        position = stop;
    }
    return pass;
}

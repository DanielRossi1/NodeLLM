#include "prompt-prefill.hpp"
#include "decode-meter.hpp"
#include "engine-mtp.hpp"
#include "step-checkpoint-engine.hpp"
#include <stdexcept>

PrefillPass prefill_prompt(Engine &engine, llama_context *context, const std::vector<llama_token> &tokens, size_t reused, size_t end,
                           size_t chunk, const PrefixPlan &prefix, const StepRequest &step, const std::function<bool()> &cancelled) {
    ensure_mtp_draft(engine, context); // before any prompt decode, so the MTP head sees the whole history
    auto decode = [&](size_t offset, size_t count) {
        if (decode_metered(context, engine.streamed.get(), llama_batch_get_one(const_cast<llama_token *>(tokens.data() + offset), static_cast<int32_t>(count))))
            throw std::runtime_error("Prompt decode failed");
        engine.cache.tokens.insert(engine.cache.tokens.end(), tokens.begin() + static_cast<std::ptrdiff_t>(offset),
                                   tokens.begin() + static_cast<std::ptrdiff_t>(offset + count));
    };
    auto save = [&](size_t offset) { save_prefix(engine, context, step.owner, tokens, offset); };
    // The checkpoint is taken where the stable system prefix (if captured now) is already behind it; at the end of the prompt
    // the whole prompt is prefilled first and the state is kept before the answer is decoded.
    const size_t at = step_checkpoint_boundary(engine, step, tokens, reused);
    const size_t kept = checkpoint_stop(at, reused, end, prefix.boundary, prefix.capture);
    const size_t stop = kept ? kept : end;
    const auto first = run_prefill_batches(reused, stop, prefix.boundary, prefix.capture, chunk, cancelled, decode, save);
    if (!kept || first.cancelled) return first;
    save_step_checkpoint(engine, context, step.owner, tokens, stop, reused);
    if (stop == end) return first;
    return run_prefill_batches(stop, end, 0, false, chunk, cancelled, decode, save);
}

#include "answer-loop.hpp"
#include "image-generation.hpp"
#include "prompt-tokens.hpp"
#include "decode-meter.hpp"
#include "generation-telemetry.hpp"
#include "prompt-prefill.hpp"
#include "request-memory.hpp"
#include "request-context.hpp"
#include "request-runtime.hpp"
#include "llama-log.hpp"
#include <chrono>
#include <algorithm>
#include <stdexcept>
constexpr size_t kWarmupChunkTokens = 64; // cancellation is checked between chunks of a warm-up

GenerationStats generate_request(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
              const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
              std::vector<float> *prompt_logits, GenerationStats &stats) {
    const int maximum_tokens = request.maximum_tokens;
    const float temperature = request.temperature, top_p = request.top_p;
    const auto &options = request.sampling;
    if (maximum_tokens < 1 || maximum_tokens > 32767 || temperature < 0 || temperature > 2 || top_p <= 0 || top_p > 1)
        throw std::runtime_error("Invalid sampling parameters");
    if (!request.images.empty() && !prompt_logits) return generate_image_request(env, engine, roles, contents, request, callback, stats);
    const auto params = context_params(engine);
    auto measured = measure_prompt(engine, roles, contents, request.tools, request.thinking);
    const auto &prompt = measured.text;
    const auto *vocab = llama_model_get_vocab(engine.model.get());
    auto &tokens = measured.tokens; // the same segments that were counted, see prompt-tokens.cpp
    const int size = static_cast<int>(tokens.size());
    if (size < 1 || size + maximum_tokens > engine.context_size)
        throw std::runtime_error("Prompt and output exceed context budget");
    stats = GenerationStats{size, 0, 2}; // stop=0, token limit=1, cancelled=2, repetition=3
    FaultPhases faults; faults.start = read_page_faults();
    const RequestContext request_context(engine, params);
    auto *context = request_context.get();
    if (!context) throw std::runtime_error("Unable to allocate inference context");
    // KV data survives only into the same owner's next request and only after a normal finish; any other exit,
    // including Java callback exceptions and cancellation, erases it. Probes (prompt_logits) always start clean.
    RequestMemory request_memory(context, engine.cache);
    const auto &owner = prompt_logits ? std::string() : options.cache_owner;
    const auto mode = prefix_reuse_mode(engine); // recurrent/hybrid: exact snapshots only, never partial truncation
    const bool keeps_prefix = mode == PrefixReuseMode::PartialKv && !owner.empty(); // a cancelled prefill keeps its finished chunks
    if (keeps_prefix) request_memory.abort_keeps_prefix = &engine.runtime.abort;
    size_t reused = NODE_REUSE_CONTEXT ? candidate_reuse(mode, engine.cache.reusable(owner, tokens)) : 0;
    if (reused > 0 && !PromptCache<llama_token>::window_covers(reused, llama_model_n_swa(engine.model.get()),
            llama_memory_seq_pos_min(request_memory.memory, 0))) reused = 0;
    const auto prefix = plan_prefix(engine, context, owner, roles, contents, request.tools, request.thinking, tokens, reused,
                                    request.prefill_only ? request.prefill_until : 0);
    reused = prefix.reused; stats.prefix_source = static_cast<int>(prefix.source); stats.prefix_boundary = static_cast<int>(prefix.boundary); faults.planned = read_page_faults();
    reused = settle_request_memory(mode, request_memory.memory, reused);
    engine.cache.owner = owner; engine.cache.tokens.assign(tokens.begin(), tokens.begin() + reused); engine.cache.forget_media(); // a text prefix never reaches an image cell
    stats.reused_tokens = static_cast<int>(reused); stats.prompt_fallback = measured.fallback ? 1 : 0;
    // Every exit reports the answer's elapsed time (zero when the prompt was never finished), including cancellation.
    std::chrono::steady_clock::time_point decode_start{};
    auto done = [&]() -> GenerationStats {
        if (decode_start != std::chrono::steady_clock::time_point{}) stats.decode_ms = static_cast<int>(std::chrono::duration_cast<
            std::chrono::milliseconds>(std::chrono::steady_clock::now() - decode_start).count());
        if (decode_start != std::chrono::steady_clock::time_point{}) record_native_log(decode_line(stats.completion_tokens, stats.decode_ms));
        const auto counts = count_major_faults(faults, read_page_faults()); stats.major_faults = counts.total; stats.prefill_major_faults = counts.prefill; stats.decode_major_faults = counts.decode;
        record_native_log(fault_phase_line(counts, read_resident_memory()));
        return stats;
    };
    auto finish = [&](int reason) { stats.reason = reason; request_memory.keep = !owner.empty(); return done(); };
    const GenerationCallbacks io(env, callback);
    if (!io.ready()) return done();
    auto cancelled = [&] { return io.cancelled(); };
    RequestRuntime runtime(engine, context, cancelled); // pool, pin, mid-graph abort and thermal back-off (request-runtime.hpp)
    auto stop = [&] { return cancelled() || (request.prefill_only && !runtime.warmup_allowed()); };
    // A warm-up without a snapshot to make has nothing to do. Otherwise the loop stops at the prefix when warming up,
    // and it saves the prefix as soon as its last token is decoded; warm-up chunks are small so cancellation is prompt.
    if (request.prefill_only && !prefix.capture) return finish(0);
    const size_t end = request.prefill_only ? prefix.boundary : tokens.size();
    const size_t chunk = request.prefill_only ? kWarmupChunkTokens : static_cast<size_t>(params.n_batch);
    const auto prefill_start = std::chrono::steady_clock::now();
    const StepRequest step{owner, roles, contents, request.tools, request.thinking, request.prefill_only, request.settled_index, request.settled_turn};
    const auto pass = prefill_prompt(engine, context, tokens, reused, end, chunk, prefix, step, stop);
    if (pass.prefix_skipped) stats.prefix_boundary = 0; // not saved (low memory): a warm-up reports it as not saved
    if (pass.cancelled && keeps_prefix) request_memory.keep = true; // chunks decoded so far are exactly in the cache
    if (pass.cancelled) return pass.low_memory ? finish(4) : done(); // low memory = 4
    faults.prefilled = read_page_faults(); faults.prefill_finished = true;
    decode_start = std::chrono::steady_clock::now(); request_memory.abort_keeps_prefix = nullptr;
    stats.prefill_ms = static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(decode_start - prefill_start).count());
    record_native_log(prefill_line(static_cast<int>(end - std::min(end, reused)), stats.reused_tokens, stats.prefill_ms));
    if (request.prefill_only) return finish(0);
    if (prompt_logits) {
        const auto *logits = llama_get_logits_ith(context, -1);
        if (!logits) throw std::runtime_error("Prompt logits unavailable");
        prompt_logits->assign(logits, logits + llama_vocab_n_tokens(vocab));
    }
    const int outcome = run_answer({engine, context, request, io, runtime, stats, prompt, tokens.size(), owner, true, nullptr});
    return outcome == kAnswerSilent ? done() : finish(outcome);
}

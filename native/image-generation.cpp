#include "image-generation.hpp"
#include "answer-loop.hpp"
#include "image-eval.hpp"
#include "kv-clear.hpp"
#include "llama-log.hpp"
#include "prompt-controls.hpp"
#include "request-context.hpp"
#include "request-memory.hpp"
#include <chrono>

namespace {
int since_ms(std::chrono::steady_clock::time_point start) {
    return static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count());
}
}  // namespace

GenerationStats generate_image_request(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
                                       const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
                                       GenerationStats &stats) {
    if (!engine.vision) throw std::runtime_error("No vision projector is attached to the loaded model.");
    if (engine.batch || engine.streaming || engine.gpu)
        throw std::runtime_error("Images need the single-sequence CPU engine with resident weights.");
    auto rendered = engine.prompt_template->render_pieces(roles, contents, request.tools, request.thinking,
        [&engine]() -> const PromptControls & { return cached_controls(engine); });
    auto prompt = tokenize_image_prompt(engine, rendered.pieces, request.images);
    if (prompt.tokens < 1 || prompt.tokens + static_cast<size_t>(request.maximum_tokens) > static_cast<size_t>(engine.context_size))
        throw std::runtime_error("Prompt and output exceed context budget");
    stats = GenerationStats{static_cast<int>(prompt.tokens), 0, 2};
    stats.prompt_fallback = rendered.fallback ? 1 : 0;
    const RequestContext request_context(engine, context_params(engine));
    auto *context = request_context.get();
    if (!context) throw std::runtime_error("Unable to allocate inference context");
    // This turn never reuses or leaves cache content: its KV holds image embeddings that no token list can describe.
    RequestMemory memory(context, engine.cache);
    clear_kv(context);
    engine.cache.clear();
    engine.mtp.reset();  // a draft context would miss the image embeddings; the next text turn rebuilds it
    std::chrono::steady_clock::time_point answer_start{};
    auto done = [&]() -> GenerationStats {
        if (answer_start != std::chrono::steady_clock::time_point{}) stats.decode_ms = since_ms(answer_start);
        return stats;
    };
    const GenerationCallbacks io(env, callback);
    if (!io.ready()) return done();
    RequestRuntime runtime(engine, context, [&io] { return io.cancelled(); });
    const auto start = std::chrono::steady_clock::now();
    const auto eval = evaluate_image_prompt(engine, context, prompt, [&io] { return io.cancelled(); });
    stats.prefill_ms = since_ms(start);
    record_native_log("image prefill images=" + std::to_string(eval.images) + " image_tokens=" + std::to_string(prompt.image_tokens) +
        " tokens=" + std::to_string(prompt.tokens) + " n_pos=" + std::to_string(prompt.positions) + " encode_ms=" + std::to_string(eval.encode_ms) +
        " total_ms=" + std::to_string(stats.prefill_ms) + (eval.cancelled ? " cancelled" : ""));
    if (eval.cancelled) { if (eval.low_memory) stats.reason = 4; return done(); }
    PositionCursor positions;
    positions.start(eval.next_position);
    answer_start = std::chrono::steady_clock::now();
    const std::string owner;  // never a cache owner: the answer is not kept
    const int outcome = run_answer({engine, context, request, io, runtime, stats, rendered.text, prompt.tokens, owner, false, &positions});
    if (outcome != kAnswerSilent) stats.reason = outcome;
    record_native_log("image answer tokens=" + std::to_string(stats.completion_tokens) + " ms=" + std::to_string(since_ms(answer_start)));
    return done();
}

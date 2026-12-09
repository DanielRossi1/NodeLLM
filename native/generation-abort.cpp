#include "engine.hpp"
#include "abort-signal.hpp"

// Entry point of a generation request. generate_request fills `stats` as it advances, so a mid-graph cancel
// (DecodeAborted from decode_metered or the streaming ring) still reports what was produced; the request memory
// was settled while unwinding (request-memory.hpp).
GenerationStats generate(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
              const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
              std::vector<float> *prompt_logits) {
    GenerationStats stats{0, 0, 2};
    try {
        return generate_request(env, engine, roles, contents, request, callback, prompt_logits, stats);
    } catch (const DecodeAborted &) {
        return stats; // reason stays "cancelled" (2)
    }
}

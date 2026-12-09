#pragma once
// The answer of one request after its prompt is in the KV cache: sampling, optional speculation, reasoning budget, loop guards.
// Shared by the text path (generation.cpp) and the image path (image-generation.cpp).
#include "engine.hpp"
#include "explicit-positions.hpp"
#include "generation-callbacks.hpp"
#include "request-runtime.hpp"

struct AnswerSetup {
    Engine &engine;
    llama_context *context;
    const GenerateRequest &request;
    const GenerationCallbacks &io;
    RequestRuntime &runtime;
    GenerationStats &stats;
    const std::string &prompt;  // rendered prompt text: the reasoning budget reads how it ends
    size_t prompt_tokens;
    const std::string &owner;
    bool speculation;           // false for turns whose KV holds image embeddings
    PositionCursor *positions;  // null: implicit positions (text-only)
};

constexpr int kAnswerSilent = -1;
/** Returns the finish reason (stats.reason codes), or kAnswerSilent when the caller reports without one: cancel or Java failure. */
int run_answer(const AnswerSetup &setup);

#pragma once
// Generation of a turn that carries images (docs/vision-integration.md): single sequence, CPU, resident weights, fresh KV.
// Speculation, prefix snapshots, prompt-cache reuse and parallel lanes are all off for such a turn.
#include "engine.hpp"

/** Same contract as generate_request; throws std::runtime_error with a user-facing message when the turn cannot run. */
GenerationStats generate_image_request(JNIEnv *env, Engine &engine, const std::vector<std::string> &roles,
                                       const std::vector<std::string> &contents, const GenerateRequest &request, jobject callback,
                                       GenerationStats &stats);

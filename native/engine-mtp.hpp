#pragma once
// Binds the MTP draft source (mtp-draft.hpp) to the engine's reused context before its prompt is decoded, so the head
// mirrors the whole history. Only for a model loaded with its MTP block and resident weights; a temporary context
// (benchmark builds without context reuse) gets none, since the draft must not outlive the context it mirrors.
#include "engine.hpp"

inline void ensure_mtp_draft(Engine &engine, llama_context *context) {
    if (!engine.mtp_head || engine.streamed || context != engine.context.get()) return;
    if (engine.mtp && engine.mtp->target() == context) return;
    engine.mtp = MtpDraft::create(context, context_params(engine));
    if (!engine.mtp) engine.mtp_head = false;  // creation failed: plain or n-gram decoding, no retry on every request
}

// Measured switch for MTP drafting (native/mtp-draft.hpp); see the note in bridge.cpp.
constexpr bool kMtpDraftsEnabled = false;

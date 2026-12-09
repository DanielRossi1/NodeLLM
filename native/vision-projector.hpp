#pragma once
// Projector (mmproj) load probe: initializes the mtmd context of a projector next to a loaded language model, reports what it
// found, and frees it again. Nothing stays attached to the engine and no image is encoded (docs/vision-integration.md).
#include <cstdint>
#include <string>
#include "projector-file.hpp"
#include <memory>
#include "vision-context.hpp"

struct llama_model;

struct ProjectorReport {
    bool loaded = false;            // mtmd_init_from_file returned a context
    bool vision = false;            // mtmd_support_vision of that context
    bool audio = false;             // reported only; audio input is a separate capability
    bool mrope = false;             // mtmd_decode_use_mrope: positions follow n_pos, not n_tokens
    std::string error;              // empty when loaded; otherwise why the projector was refused
    std::string projector_type;     // clip.projector_type of the file (GGUF metadata), empty when unreadable
    int64_t projection_dim = 0;     // clip.vision.projection_dim; 0 when absent
    uint64_t file_bytes = 0;
    int64_t init_ms = 0;
    int64_t rss_delta_bytes = 0;    // whole-process RssAnon + RssFile growth across init; an estimate, other threads may allocate
};

/** Image tokens one image may take unless the master configures another cap (dynamic-resolution projectors resize to fit). */
constexpr int kDefaultImageTokens = 256;

/** Loads the projector next to [model]. With [keep] the context stays attached (the caller owns it and frees it before the model);
 *  without it the context is freed again (probe). [abort] is polled during encodes. Failures are returned in the report. */
ProjectorReport open_projector(const std::string &path, llama_model *model, int threads, int max_image_tokens, AbortSignal *abort,
                               std::unique_ptr<VisionContext> *keep);

/** Single physical inference slot: the caller holds the engine lock, so no decode runs on [model] meanwhile.
 *  Failures are returned in the report; the model is only read, never modified. */
ProjectorReport probe_projector(const std::string &path, llama_model *model, int threads);

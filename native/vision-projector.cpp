#include "vision-projector.hpp"
#include "llama-log.hpp"
#include "page-faults.hpp"
#include "mtmd.h"
#include "gguf.h"
#include <chrono>
#include <exception>
#include <memory>

namespace {
void route_projector_log(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN && text) record_native_log(std::string("mtmd: ") + text);
}

struct ContextDeleter { void operator()(mtmd_context *context) const { mtmd_free(context); } };
struct GgufDeleter { void operator()(gguf_context *context) const { gguf_free(context); } };

uint64_t resident_bytes() {
    const ResidentMemory memory = read_resident_memory();
    return memory.file_bytes + memory.anon_bytes;
}

/** Metadata only (no tensor data is read). Leaves the fields unset when the file is not a readable GGUF. */
void read_metadata(const std::string &path, ProjectorReport &report) {
    gguf_init_params params{true, nullptr};
    std::unique_ptr<gguf_context, GgufDeleter> gguf(gguf_init_from_file(path.c_str(), params));
    if (!gguf) return;
    const int64_t type = gguf_find_key(gguf.get(), "clip.projector_type");
    if (type >= 0 && gguf_get_kv_type(gguf.get(), type) == GGUF_TYPE_STRING) report.projector_type = gguf_get_val_str(gguf.get(), type);
    const int64_t dim = gguf_find_key(gguf.get(), "clip.vision.projection_dim");
    if (dim >= 0 && gguf_get_kv_type(gguf.get(), dim) == GGUF_TYPE_UINT32) report.projection_dim = gguf_get_val_u32(gguf.get(), dim);
}
}  // namespace

ProjectorReport probe_projector(const std::string &path, llama_model *model, int threads) {
    ProjectorReport report;
    try {
        if (!model) { report.error = "No language model is loaded."; return report; }
        if (!projector_file_usable(path, report.error, report.file_bytes)) return report;
        read_metadata(path, report);
        mtmd_log_set(route_projector_log, nullptr);
        mtmd_context_params params = mtmd_context_params_default();
        params.use_gpu = false;       // CPU only until a projector GPU path is measured on the target
        params.print_timings = false;
        params.warmup = false;        // no encode: the smoke proves load, not image output
        params.n_threads = threads;
        const uint64_t before = resident_bytes();
        const auto start = std::chrono::steady_clock::now();
        std::unique_ptr<mtmd_context, ContextDeleter> context(mtmd_init_from_file(path.c_str(), model, params));
        report.init_ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
        report.rss_delta_bytes = static_cast<int64_t>(resident_bytes()) - static_cast<int64_t>(before);
        if (!context) { report.error = "The projector does not match this language model or is not a supported GGUF."; return report; }
        report.loaded = true;
        report.vision = mtmd_support_vision(context.get());
        report.audio = mtmd_support_audio(context.get());
        report.mrope = mtmd_decode_use_mrope(context.get());
        if (!report.vision) report.error = "The projector loaded but has no vision encoder.";
    } catch (const std::exception &error) {
        report.error = error.what();
    } catch (...) {
        report.error = "Projector load failed unexpectedly.";
    }
    return report;
}

#include "session.hpp"

#include "devices.hpp"
#include "ggml-backend.h"
#include "llama-ext.h"
#include "llama.h"
#include "sysfs.hpp"

namespace prof {

static double ms_since(long long t0) { return (double) (monotonic_ns() - t0) / 1e6; }

Session::~Session() {
    if (ctx) llama_free(ctx);
    if (model) llama_model_free(model);
}

bool Session::init_backends() {
    sampler.set_phase("backend_init");
    long long t = monotonic_ns();
    // ggml dlopens libggml-*.so from the executable's directory (or GGML_BACKEND_DIR), not from LD_LIBRARY_PATH.
    ggml_backend_load_all();
    llama_backend_init();
    res.backend_init_ms = ms_since(t);
    res.devices = list_devices();
    res.system_info = llama_print_system_info();
    if (ggml_backend_dev_count() == 0) {
        res.error = "no ggml backend loaded: copy libggml*.so next to llm-profiler (or set GGML_BACKEND_DIR)";
        return false;
    }
    return true;
}

static bool on_progress(float p, void * user) {
    auto * s = static_cast<Session *>(user);
    static const float marks[4] = {0.25f, 0.50f, 0.75f, 1.0f};
    while (s->next_mark < 4 && p >= marks[s->next_mark] - 1e-6f)
        s->res.load_progress_ms[s->next_mark++] = ms_since(s->t0_ns);
    return true;
}

bool Session::load_model() {
    sampler.set_phase("model_load");
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = res.args.ngl;
    mp.progress_callback = on_progress;
    mp.progress_callback_user_data = this;
    read_key_kb("/proc/self/status", "VmRSS", res.rss_before_kb);
    t0_ns = monotonic_ns();
    model = llama_model_load_from_file(res.args.model.c_str(), mp);
    res.load_ms = ms_since(t0_ns);
    read_key_kb("/proc/self/status", "VmRSS", res.rss_after_kb);
    if (!model) { res.error = "llama_model_load_from_file failed: " + res.args.model; return false; }
    char desc[256] = {0};
    llama_model_desc(model, desc, sizeof desc);
    res.model_desc = desc;
    res.model_bytes = llama_model_size(model);
    res.model_params = llama_model_n_params(model);
    return true;
}

bool Session::create_context() {
    sampler.set_phase("ctx_create");
    const Args & a = res.args;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = a.ctx > 0 ? (uint32_t) a.ctx : (uint32_t) (a.prompt + a.gen + 32);
    cp.n_batch = (uint32_t) a.batch;
    cp.n_ubatch = (uint32_t) a.ubatch;
    cp.n_outputs_max = (uint32_t) a.outputs_max;
    cp.n_threads = cp.n_threads_batch = a.threads;
    cp.flash_attn_type = a.flash_attn ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cp.no_perf = false;  // default is true in this fork: llama_perf_context would be all zeros
    if (a.op_timing) { cp.cb_eval = &OpTimer::callback; cp.cb_eval_user_data = &ops; }
    long long t = monotonic_ns();
    ctx = llama_init_from_model(model, cp);
    res.ctx_ms = ms_since(t);
    if (!ctx) { res.error = "llama_init_from_model failed"; return false; }
    res.n_ctx = (int) llama_n_ctx(ctx);
    res.n_ubatch = (int) llama_n_ubatch(ctx);
    res.n_threads = llama_n_threads(ctx);
    if ((int) res.n_ctx < a.prompt + a.gen) {
        res.error = "context " + std::to_string(res.n_ctx) + " smaller than prompt+gen";
        return false;
    }
    return true;
}

// Compute buffers only exist after the first graph has been reserved/run, so call after warmup.
void Session::capture_memory() {
    res.buffers.clear();
    for (const auto & kv : llama_get_memory_breakdown(ctx)) {
        BufferMem b;
        b.buft = ggml_backend_buft_name(kv.first);
        b.host = ggml_backend_buft_is_host(kv.first);
        b.model = kv.second.model;
        b.context = kv.second.context;
        b.compute = kv.second.compute;
        res.buffers.push_back(b);
    }
    res.state_bytes = llama_state_get_size(ctx);
}

}  // namespace prof

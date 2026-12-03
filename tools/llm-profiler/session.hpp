// Model + context lifetime and the phases that set them up.
#pragma once
#include <string>

#include "op_timing.hpp"
#include "results.hpp"
#include "sampler.hpp"

struct llama_model;
struct llama_context;

namespace prof {

struct Session {
    Results & res;
    Sampler & sampler;
    OpTimer ops;
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    long long t0_ns = 0;  // model load start, used by the progress callback
    int next_mark = 0;

    Session(Results & r, Sampler & s) : res(r), sampler(s) {}
    ~Session();
    bool init_backends();   // phase "backend_init"
    bool load_model();      // phase "model_load"
    bool create_context();  // phase "ctx_create"
    void capture_memory();  // fills res.buffers / sizes
};

// Decode phases (warmup / prefill / decode); require a created context.
bool run_warmup(Session & s);
bool run_prefill(Session & s);
bool run_decode(Session & s);

}  // namespace prof

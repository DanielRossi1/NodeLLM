#include "request-runtime.hpp"
#include <algorithm>
#include <chrono>
#include <thread>

namespace {
// Parallel lanes decode on their own threads and the GPU path has no CPU graph worth pooling: both keep ggml's pools.
bool pool_applies(const Engine &engine) { return !engine.gpu && !engine.batch; }
}  // namespace

RequestRuntime::RequestRuntime(Engine &engine, llama_context *context, std::function<bool()> cancelled)
    : engine_(engine), context_(context) {
    auto &runtime = engine.runtime;
    if (pool_applies(engine)) {
        const ComputePool::Plan plan{engine.threads, engine.threads_batch, engine.streamed != nullptr};
        if (runtime.pool && !(runtime.pool->plan() == plan)) { runtime.pool->detach(context); runtime.pool.reset(); }
        if (!runtime.pool) runtime.pool = ComputePool::create(plan);  // null keeps the disposable pools
        if (runtime.pool) { runtime.pool->attach(context); pin_ = std::make_unique<ComputePool::CallerPin>(*runtime.pool); }
    }
    runtime.abort.arm(std::move(cancelled));
    llama_set_abort_callback(context, AbortSignal::callback, &runtime.abort);
    if (engine.streamed && engine.streamed->streams_blocks()) engine.streamed->ring().set_abort_check([&runtime] { return runtime.abort.poll_now(); });
    applied_decode_ = engine.threads; applied_batch_ = engine.threads_batch;
}

RequestRuntime::~RequestRuntime() {
    if (engine_.streamed && engine_.streamed->streams_blocks()) engine_.streamed->ring().set_abort_check(nullptr);
    llama_set_abort_callback(context_, nullptr, nullptr);
    engine_.runtime.abort.disarm();
    if (applied_decode_ != engine_.threads || applied_batch_ != engine_.threads_batch)
        llama_set_n_threads(context_, engine_.threads, engine_.threads_batch);  // thermal caps end with the request
    if (engine_.runtime.pool) engine_.runtime.pool->park();  // workers sleep between requests
}

void RequestRuntime::after_token() {
    const ThermalBand band = current_thermal_band();
    if (band == ThermalBand::Normal && applied_decode_ == engine_.threads && applied_batch_ == engine_.threads_batch) return;
    const ThermalPlan decode = thermal_plan(band, engine_.threads), batch = thermal_plan(band, engine_.threads_batch);
    if (decode.threads != applied_decode_ || batch.threads != applied_batch_) {
        llama_set_n_threads(context_, decode.threads, batch.threads);
        applied_decode_ = decode.threads; applied_batch_ = batch.threads;
    }
    if (decode.sleep_ms > 0) std::this_thread::sleep_for(std::chrono::milliseconds(decode.sleep_ms));
}

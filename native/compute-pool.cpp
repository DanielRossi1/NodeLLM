#include "compute-pool.hpp"
#include "ggml-backend.h"
#include "test-knobs.hpp"
#include <sched.h>

namespace {
struct Entry {
    ggml_threadpool_t (*create)(ggml_threadpool_params *) = nullptr;
    void (*release)(ggml_threadpool_t) = nullptr;
    void (*pause)(ggml_threadpool_t) = nullptr;
    void (*resume)(ggml_threadpool_t) = nullptr;
    int (*tids)(ggml_threadpool_t, int32_t *, int) = nullptr;
    bool (*pin_mask)(int, bool *, int) = nullptr;  // optional: without it the pool is simply not pinned
    bool complete() const { return create && release && pause && resume && tids; }
};

Entry entry_points() {
    Entry entry;
    ggml_backend_dev_t device = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    ggml_backend_reg_t reg = device ? ggml_backend_dev_backend_reg(device) : nullptr;
    if (!reg) return entry;
    auto find = [&](const char *name) { return ggml_backend_reg_get_proc_address(reg, name); };
    entry.create = reinterpret_cast<decltype(entry.create)>(find("ggml_threadpool_new"));
    entry.release = reinterpret_cast<decltype(entry.release)>(find("ggml_threadpool_free"));
    entry.pause = reinterpret_cast<decltype(entry.pause)>(find("ggml_threadpool_pause"));
    entry.resume = reinterpret_cast<decltype(entry.resume)>(find("ggml_threadpool_resume"));
    entry.tids = reinterpret_cast<decltype(entry.tids)>(find("ggml_threadpool_get_tids"));
    entry.pin_mask = reinterpret_cast<decltype(entry.pin_mask)>(find("ggml_cpu_pin_mask"));
    return entry;
}

const Entry &entry() { static const Entry value = entry_points(); return value; }

ggml_threadpool_t make_pool(int threads, bool streamed, std::vector<bool> *mask_out) {
    ggml_threadpool_params params{};
    params.n_threads = threads;
    params.prio = GGML_SCHED_PRIO_NORMAL;
    params.poll = static_cast<uint32_t>(test_pool_poll(ComputePool::poll_level(streamed)));
    params.strict_cpu = false;  // every worker may use any of the pinned cores; EAS balances them
    params.paused = false;
    bool pinned = entry().pin_mask && entry().pin_mask(threads, params.cpumask, GGML_MAX_N_THREADS);
    if (mask_out) {
        mask_out->clear();
        if (pinned) mask_out->assign(params.cpumask, params.cpumask + GGML_MAX_N_THREADS);
    }
    return entry().create(&params);
}
}  // namespace

std::unique_ptr<ComputePool> ComputePool::create(const Plan &plan) {
    if (!entry().complete() || plan.decode_threads < 1 || plan.batch_threads < 1) return nullptr;
    std::unique_ptr<ComputePool> pool(new ComputePool(plan));
    pool->decode_ = make_pool(plan.decode_threads, plan.streamed, &pool->caller_mask_);
    if (!pool->decode_) return nullptr;
    if (plan.batch_threads != plan.decode_threads) pool->batch_ = make_pool(plan.batch_threads, plan.streamed, nullptr);
    return pool;
}

ComputePool::~ComputePool() {
    if (decode_) entry().release(decode_);
    if (batch_) entry().release(batch_);
}

void ComputePool::attach(llama_context *context) { llama_attach_threadpool(context, decode_, batch_ ? batch_ : decode_); }
void ComputePool::detach(llama_context *context) { llama_detach_threadpool(context); }

void ComputePool::park() {
    entry().pause(decode_);
    if (batch_) entry().pause(batch_);
}

void ComputePool::wake() {
    entry().resume(decode_);
    if (batch_) entry().resume(batch_);
}

std::vector<int32_t> ComputePool::tids() const {
    std::vector<int32_t> values(static_cast<size_t>(plan_.decode_threads + (batch_ ? plan_.batch_threads : 0)), 0);
    int written = entry().tids(decode_, values.data(), plan_.decode_threads);
    if (batch_) written += entry().tids(batch_, values.data() + written, plan_.batch_threads);
    values.resize(static_cast<size_t>(written));
    return values;
}

struct ComputePool::CallerPin::Saved { cpu_set_t previous; };

ComputePool::CallerPin::CallerPin(const ComputePool &pool) {
    if (pool.caller_mask_.empty()) return;
    cpu_set_t wanted;
    CPU_ZERO(&wanted);
    for (size_t cpu = 0; cpu < pool.caller_mask_.size() && cpu < CPU_SETSIZE; ++cpu)
        if (pool.caller_mask_[cpu]) CPU_SET(static_cast<int>(cpu), &wanted);
    saved_ = std::make_unique<Saved>();
    // A refused call (sandbox, offline core) leaves the thread where it was: pinning is an optimisation only.
    active_ = sched_getaffinity(0, sizeof(cpu_set_t), &saved_->previous) == 0 && sched_setaffinity(0, sizeof(cpu_set_t), &wanted) == 0;
}

ComputePool::CallerPin::~CallerPin() {
    if (active_) sched_setaffinity(0, sizeof(cpu_set_t), &saved_->previous);
}

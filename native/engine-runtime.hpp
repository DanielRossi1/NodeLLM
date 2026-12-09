#pragma once
// State of the CPU runtime that outlives a request (request-runtime.hpp): the persistent compute pool and the abort
// flag the llama abort callback reads. Owned by the Engine, declared before its context (the context points into it).
#include "compute-pool.hpp"
#include "abort-signal.hpp"
#include <memory>

struct EngineRuntime {
    std::unique_ptr<ComputePool> pool;
    AbortSignal abort;
};

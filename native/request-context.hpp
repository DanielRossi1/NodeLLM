#pragma once
// The inference context of one request: the engine's reused allocation, or a fresh one (NODE_REUSE_CONTEXT off, benchmark control).
#include "engine.hpp"
#include <memory>

class RequestContext {
public:
    RequestContext(Engine &engine, const llama_context_params &params) : fresh_(nullptr, llama_free) {
#if NODE_REUSE_CONTEXT
        if (!engine.context) engine.context.reset(llama_init_from_model(engine.model.get(), params));
        context_ = engine.context.get();
#else
        fresh_.reset(llama_init_from_model(engine.model.get(), params));
        context_ = fresh_.get();
#endif
    }
    llama_context *get() const { return context_; }

private:
    std::unique_ptr<llama_context, decltype(&llama_free)> fresh_;
    llama_context *context_ = nullptr;
};

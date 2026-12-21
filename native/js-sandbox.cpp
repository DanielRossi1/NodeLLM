#include "js-sandbox.hpp"
#include <chrono>
#include "js-modules.hpp"
extern "C" {
#include "quickjs.h"
}

namespace {
struct Limits {
    std::chrono::steady_clock::time_point deadline;
    std::string output;
    bool overflow = false;
    bool timedOut = false;
};
int interrupt(JSRuntime *, void *opaque) {
    auto *limits = static_cast<Limits *>(opaque);
    if (!limits->overflow && std::chrono::steady_clock::now() >= limits->deadline) limits->timedOut = true;
    return limits->overflow || limits->timedOut;
}
JSValue print(JSContext *ctx, JSValueConst, int argc, JSValueConst *argv) {
    auto *limits = static_cast<Limits *>(JS_GetRuntimeOpaque(JS_GetRuntime(ctx)));
    for (int i = 0; i < argc; i++) {
        size_t length = 0;
        const char *value = JS_ToCStringLen(ctx, &length, argv[i]);
        if (!value) return JS_EXCEPTION;
        if (limits->output.size() + length + 2 > 16384) {
            limits->overflow = true;
            JS_FreeCString(ctx, value);
            return JS_ThrowRangeError(ctx, "Output is over 16 KiB");
        }
        if (i) limits->output += ' ';
        limits->output.append(value, length);
        JS_FreeCString(ctx, value);
    }
    limits->output += '\n';
    return JS_UNDEFINED;
}
}  // namespace

std::string nodellm_js_run(const std::string &source, const NodeModules *modules) {
    Limits limits{std::chrono::steady_clock::now() + std::chrono::seconds(2), "", false};
    JSRuntime *runtime = JS_NewRuntime();
    if (!runtime) return "ERROR\nRuntime memory is unavailable";
    JS_SetMemoryLimit(runtime, 16 * 1024 * 1024);
    JS_SetMaxStackSize(runtime, 512 * 1024);
    JS_SetRuntimeOpaque(runtime, &limits);
    JS_SetInterruptHandler(runtime, interrupt, &limits);
    if (modules) nodellm_js_install_modules(runtime, modules);
    JSContext *context = JS_NewContext(runtime);
    if (!context) { JS_FreeRuntime(runtime); return "ERROR\nContext memory is unavailable"; }
    JSValue global = JS_GetGlobalObject(context);
    // Blocking Atomics.wait cannot honor an interpreter interrupt deadline.
    JS_SetPropertyStr(context, global, "Atomics", JS_UNDEFINED);
    JS_SetPropertyStr(context, global, "SharedArrayBuffer", JS_UNDEFINED);
    JS_SetPropertyStr(context, global, "print", JS_NewCFunction(context, print, "print", 1));
    JSValue console = JS_NewObject(context);
    JS_SetPropertyStr(context, console, "log", JS_NewCFunction(context, print, "log", 1));
    JS_SetPropertyStr(context, global, "console", console);
    JS_FreeValue(context, global);
    // A project entry is a module only with top-level import/export; otherwise it runs as a classic (sloppy) script.
    const bool moduleEntry = modules && nodellm_js_is_module_source(source);
    JSValue result = moduleEntry ? nodellm_js_evaluate_entry(context, source, modules)
                                 : JS_Eval(context, source.data(), source.size(), "snippet.js", JS_EVAL_TYPE_GLOBAL);
    bool failed = JS_IsException(result);
    JSValue error = failed ? JS_GetException(context) : JS_UNDEFINED;
    if (moduleEntry) {
        // A module evaluates as a promise: its errors arrive as a rejection, after the queued jobs have run.
        JSContext *pending = nullptr;
        while (JS_ExecutePendingJob(runtime, &pending) > 0) {}
        if (!failed && JS_PromiseState(context, result) == JS_PROMISE_REJECTED) {
            failed = true;
            error = JS_PromiseResult(context, result);
        }
    }
    if (failed) {
        // The host reads the fixed "time limit exceeded" line to report the run as timed out; QuickJS only says "interrupted".
        const char *message = limits.timedOut ? nullptr : JS_ToCString(context, error);
        limits.output += limits.timedOut ? "JavaScript time limit exceeded" : message ? std::string(message).substr(0, 1024) : "JavaScript error";
        if (message) JS_FreeCString(context, message);
        JS_FreeValue(context, error);
    }
    JS_FreeValue(context, result);
    JS_FreeContext(context); JS_FreeRuntime(runtime);
    return std::string(failed ? "ERROR\n" : "OK\n") + limits.output;
}

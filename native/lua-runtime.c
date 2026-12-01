#define _POSIX_C_SOURCE 200809L
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "lua-context.h"
#include "lua-runtime.h"
#include "third_party/lua/lauxlib.h"

#define HOOK_INSTRUCTIONS 1000

static long long monotonicMillis(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (long long)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

NodeLuaContext *nodellm_lua_context(lua_State *L) {
    void *userdata = NULL;
    lua_getallocf(L, &userdata);
    return (NodeLuaContext *)userdata;
}

void nodellm_lua_abort(NodeLuaContext *context) {
    longjmp(context->closing ? context->closeEscape : context->runEscape, 1);
}

// Enforces heapLimit for every allocation, including the ones made by Lua itself.
static void *allocate(void *userdata, void *pointer, size_t oldSize, size_t newSize) {
    NodeLuaContext *context = userdata;
    size_t previous = pointer ? oldSize : 0;
    if (newSize == 0) {
        free(pointer);
        context->heapUsed -= previous;
        return NULL;
    }
    if (newSize > context->heapLimit - (context->heapUsed - previous)) return NULL;
    void *next = realloc(pointer, newSize);
    if (next) context->heapUsed = context->heapUsed - previous + newSize;
    return next;
}

// Runs every HOOK_INSTRUCTIONS instructions, including during close, so no loop can
// outlive the deadline. It is not called inside __gc, which setmetatable forbids.
static void enforceDeadline(lua_State *L, lua_Debug *debug) {
    NodeLuaContext *context = nodellm_lua_context(L);
    (void)debug;
    if (monotonicMillis() < context->deadlineMillis) return;
    context->result->timedOut = 1;
    nodellm_lua_abort(context);
}

static int traceback(lua_State *L) {
    const char *message = lua_tostring(L, 1);
    if (!message) {
        luaL_tolstring(L, 1, NULL);
        message = lua_tostring(L, -1);
    }
    luaL_traceback(L, L, message, 1);
    return 1;
}

static void reportLoadOrRunError(lua_State *L, NodeLuaContext *context) {
    size_t length = 0;
    const char *message = lua_tolstring(L, -1, &length);
    if (!message) { message = "error"; length = 5; }
    nodellm_lua_write(L, &context->result->stderrBuffer, message, length);
    nodellm_lua_write(L, &context->result->stderrBuffer, "\n", 1);
    context->result->exitCode = 1;
}

static void execute(lua_State *L, const char *code, size_t length) {
    NodeLuaContext *context = nodellm_lua_context(L);
    int status;
    lua_pushcfunction(L, traceback);
    status = luaL_loadbufferx(L, code, length, "=script", "t");
    if (status == LUA_OK) status = lua_pcall(L, 0, 0, 1);
    if (status != LUA_OK) reportLoadOrRunError(L, context);
}

// Reports the limit that stopped the script, if any, without another abort.
static void describeStop(NodeLuaContext *context) {
    const char *text = context->result->timedOut ? "Tempo massimo Lua superato\n"
                     : context->result->truncated ? "Output Lua oltre il limite\n"
                     : "Limite di memoria o sandbox Lua superato\n";
    size_t length = strlen(text);
    NodeLuaBuffer *buffer = &context->result->stderrBuffer;
    size_t room = context->outputLimit - buffer->length;
    if (length > room) length = room;
    memcpy(buffer->data + buffer->length, text, length);
    buffer->length += length;
    context->result->exitCode = 1;
}

static int panicAbort(lua_State *L) {
    nodellm_lua_abort(nodellm_lua_context(L));
}

static void clearResult(NodeLuaResult *result) {
    result->stdoutBuffer.length = 0;
    result->stderrBuffer.length = 0;
    result->exitCode = 0;
    result->timedOut = 0;
    result->truncated = 0;
}

static int validArguments(const char *code, size_t codeLength, const NodeLuaLimits *limits,
                          const NodeLuaResult *result) {
    if (!code && codeLength) return 0;
    if (!limits || !result || limits->heapBytes == 0 || limits->timeoutMillis == 0 || limits->outputBytes == 0) return 0;
    if (!result->stdoutBuffer.data || !result->stderrBuffer.data) return 0;
    return result->stdoutBuffer.capacity >= limits->outputBytes && result->stderrBuffer.capacity >= limits->outputBytes;
}

int nodellm_lua_run(const char *code, size_t codeLength, const char *input, size_t inputLength,
                    const NodeLuaLimits *limits, NodeLuaResult *result, const NodeModules *modules) {
    if (!validArguments(code, codeLength, limits, result)) return -1;
    clearResult(result);
    NodeLuaContext context;
    memset(&context, 0, sizeof(context));
    context.heapLimit = limits->heapBytes;
    context.outputLimit = limits->outputBytes;
    context.deadlineMillis = monotonicMillis() + limits->timeoutMillis;
    context.result = result;
    context.input = input ? input : "";
    context.inputLength = input ? inputLength : 0;
    lua_State *L = lua_newstate(allocate, &context);
    if (!L) return -1;
    lua_atpanic(L, panicAbort);
    if (setjmp(context.runEscape) == 0) {
        nodellm_lua_open_sandbox_libs(L);
        nodellm_lua_open_modules(L, modules);
        nodellm_lua_open_io(L);
        lua_sethook(L, enforceDeadline, LUA_MASKCOUNT, HOOK_INSTRUCTIONS);
        execute(L, code, codeLength);
    } else {
        describeStop(&context);
    }
    context.closing = 1;
    if (setjmp(context.closeEscape) == 0) {
        lua_close(L);
    } else {
        // Finalizers cannot run under this sandbox; close only stopped on the deadline.
        result->exitCode = 1;
    }
    return 0;
}

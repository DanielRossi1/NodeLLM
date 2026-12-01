#pragma once
#include <setjmp.h>
#include <stddef.h>
#include "lua-runtime.h"
#include "sandbox-modules.h"
#include "third_party/lua/lua.h"

// Per-run state. It is the allocator userdata, so C functions reach it through
// lua_getallocf() without globals. Aborts leave the Lua state through longjmp,
// which Lua code cannot intercept with pcall.
typedef struct {
    size_t heapLimit;
    size_t heapUsed;
    long long deadlineMillis;
    size_t outputLimit;
    NodeLuaResult *result;
    const char *input;
    size_t inputLength;
    size_t inputOffset;
    int closing;
    jmp_buf runEscape;
    jmp_buf closeEscape;
} NodeLuaContext;

NodeLuaContext *nodellm_lua_context(lua_State *L);
void nodellm_lua_abort(NodeLuaContext *context) __attribute__((noreturn));
void nodellm_lua_write(lua_State *L, NodeLuaBuffer *buffer, const char *text, size_t length);
void nodellm_lua_open_io(lua_State *L);
void nodellm_lua_open_sandbox_libs(lua_State *L);
void nodellm_lua_open_modules(lua_State *L, const NodeModules *modules);

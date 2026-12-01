#include <string.h>
#include "lua-context.h"
#include "third_party/lua/lauxlib.h"
#include "third_party/lua/lualib.h"

// Replaces a global with a guard closure whose upvalue is the original function.
static void guardGlobal(lua_State *L, const char *name, lua_CFunction guard) {
    lua_getglobal(L, name);
    lua_pushcclosure(L, guard, 1);
    lua_setglobal(L, name);
}

// Binary chunks are rejected by mode; the mode defaults to text only.
static int textOnlyLoad(lua_State *L) {
    int total = lua_gettop(L);
    if (total < 3) { lua_settop(L, 3); total = 3; }
    if (lua_isnil(L, 3)) { lua_pushliteral(L, "t"); lua_replace(L, 3); }
    const char *mode = lua_tostring(L, 3);
    if (mode && strchr(mode, 'b')) {
        lua_pushnil(L);
        lua_pushliteral(L, "binary chunks are not allowed");
        return 2;
    }
    lua_pushvalue(L, lua_upvalueindex(1));
    lua_insert(L, 1);
    lua_call(L, total, LUA_MULTRET);
    return lua_gettop(L);
}

// A metatable with __gc would attach a finalizer, which would run unbounded Lua code.
static int guardedSetmetatable(lua_State *L) {
    int total = lua_gettop(L);
    if (lua_type(L, 2) == LUA_TTABLE) {
        lua_pushliteral(L, "__gc");
        int hasFinalizer = lua_rawget(L, 2) != LUA_TNIL;
        lua_pop(L, 1);
        if (hasFinalizer) return luaL_error(L, "__gc metamethods are not allowed");
    }
    lua_pushvalue(L, lua_upvalueindex(1));
    lua_insert(L, 1);
    lua_call(L, total, LUA_MULTRET);
    return lua_gettop(L);
}

// Keeps os.time, os.clock and os.date; the rest of the os library is not reachable.
static void openOs(lua_State *L) {
    luaL_requiref(L, "os", luaopen_os, 0);
    lua_newtable(L);
    static const char *const allowed[] = {"time", "clock", "date", NULL};
    for (int i = 0; allowed[i]; i++) {
        lua_getfield(L, 1, allowed[i]);
        lua_setfield(L, -2, allowed[i]);
    }
    lua_setglobal(L, "os");
    lua_settop(L, 0);
}

static void openLibrary(lua_State *L, const char *name, lua_CFunction open) {
    luaL_requiref(L, name, open, 1);
    lua_pop(L, 1);
}

void nodellm_lua_open_sandbox_libs(lua_State *L) {
    openLibrary(L, "_G", luaopen_base);
    openLibrary(L, "string", luaopen_string);
    openLibrary(L, "table", luaopen_table);
    openLibrary(L, "math", luaopen_math);
    openLibrary(L, "utf8", luaopen_utf8);
    openLibrary(L, "coroutine", luaopen_coroutine);
    openOs(L);
    static const char *const removed[] = {"dofile", "loadfile", "require", "warn", NULL};
    for (int i = 0; removed[i]; i++) {
        lua_pushnil(L);
        lua_setglobal(L, removed[i]);
    }
    lua_getglobal(L, "string");
    lua_pushnil(L);
    lua_setfield(L, -2, "dump");
    lua_pop(L, 1);
    guardGlobal(L, "load", textOnlyLoad);
    guardGlobal(L, "setmetatable", guardedSetmetatable);
}

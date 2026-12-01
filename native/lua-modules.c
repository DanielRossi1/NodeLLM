#include <stdio.h>
#include <string.h>
#include "lua-context.h"
#include "sandbox-modules.h"
#include "third_party/lua/lauxlib.h"

/* Project modules for `require`, without any file access. Only the frame of this run is searched, never the host. */
#define MODULES_KEY "nodellm.modules"
#define LOADED_KEY "nodellm.loaded"
#define MODULE_NAME_BYTES 200
#define MODULE_PATH_BYTES 480

static const NodeModules *registeredModules(lua_State *L) {
    lua_getfield(L, LUA_REGISTRYINDEX, MODULES_KEY);
    const NodeModules *modules = (const NodeModules *)lua_touserdata(L, -1);
    lua_pop(L, 1);
    return modules;
}

/* Searcher in the order of package.path: "?.lua" then "?/init.lua", first under the entry directory, then the project root. */
static int findProjectModule(lua_State *L) {
    size_t nameLength = 0;
    const char *name = luaL_checklstring(L, 1, &nameLength);
    const NodeModules *modules = registeredModules(L);
    char leaf[MODULE_NAME_BYTES];
    if (!modules || modules->count == 0 || nameLength == 0 || nameLength >= sizeof leaf) {
        lua_pushnil(L);
        lua_pushfstring(L, "\n\tno project file for '%s'", name);
        return 2;
    }
    for (size_t index = 0; index < nameLength; index++) leaf[index] = name[index] == '.' ? '/' : name[index];
    leaf[nameLength] = 0;
    const char *entryDir = modules->records[0].source;
    size_t entryDirLength = nodellm_modules_entry_dir_length(modules);
    const char *templates[] = {"%s.lua", "%s/init.lua"};
    const char *roots[] = {entryDir, ""};
    size_t rootLengths[] = {entryDirLength, 0};
    for (int root = 0; root < 2; root++) {
        if (root == 0 && entryDirLength == 0) continue;
        for (int template = 0; template < 2; template++) {
            char withSuffix[MODULE_PATH_BYTES];
            char candidate[MODULE_PATH_BYTES];
            size_t suffixed = (size_t)snprintf(withSuffix, sizeof withSuffix, templates[template], leaf);
            if (suffixed >= sizeof withSuffix) continue;
            size_t length = nodellm_modules_join(candidate, sizeof candidate, roots[root], rootLengths[root], withSuffix, suffixed);
            const NodeModule *record = length ? nodellm_modules_find(modules, candidate, length) : NULL;
            if (!record) continue;
            lua_pushfstring(L, "@%s", candidate);
            if (luaL_loadbufferx(L, record->source, record->sourceLength, lua_tostring(L, -1), "t") != LUA_OK) return lua_error(L);
            lua_pushstring(L, candidate);
            return 2;
        }
    }
    lua_pushnil(L);
    lua_pushfstring(L, "\n\tno project file for '%s'", name);
    return 2;
}

/* require: package.loaded first, then the project searcher; a module result is cached as in Lua 5.4. */
static int requireModule(lua_State *L) {
    const char *name = luaL_checkstring(L, 1);
    lua_settop(L, 1);
    lua_getfield(L, LUA_REGISTRYINDEX, LOADED_KEY);          /* 2 */
    lua_getfield(L, 2, name);                                /* 3 */
    if (lua_toboolean(L, 3)) return 1;
    lua_settop(L, 2);
    lua_pushcfunction(L, findProjectModule);                 /* 3 */
    lua_pushvalue(L, 1);
    lua_call(L, 1, 2);                                       /* 3 loader or nil, 4 extra or message */
    if (!lua_isfunction(L, 3)) return luaL_error(L, "module '%s' not found:%s", name, lua_tostring(L, 4));
    lua_pushvalue(L, 3);
    lua_pushvalue(L, 1);
    lua_pushvalue(L, 4);
    lua_call(L, 2, 1);                                       /* 5 */
    if (!lua_isnil(L, 5)) {
        lua_pushvalue(L, 5);
        lua_setfield(L, 2, name);
    }
    lua_getfield(L, 2, name);                                /* 6 */
    if (lua_isnil(L, 6)) {
        lua_pop(L, 1);
        lua_pushboolean(L, 1);
        lua_pushvalue(L, -1);
        lua_setfield(L, 2, name);
    }
    lua_pushvalue(L, 4);
    return 2;
}

/* Plain code keeps `require` absent; a project run gets it, bound to its own frame only. */
void nodellm_lua_open_modules(lua_State *L, const NodeModules *modules) {
    if (!modules || modules->count == 0) return;
    lua_pushlightuserdata(L, (void *)modules);
    lua_setfield(L, LUA_REGISTRYINDEX, MODULES_KEY);
    lua_newtable(L);
    lua_setfield(L, LUA_REGISTRYINDEX, LOADED_KEY);
    lua_pushcfunction(L, requireModule);
    lua_setglobal(L, "require");
}

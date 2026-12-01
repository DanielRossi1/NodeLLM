#include <stdio.h>
#include <string.h>
#include "lua-context.h"
#include "third_party/lua/lauxlib.h"

void nodellm_lua_write(lua_State *L, NodeLuaBuffer *buffer, const char *text, size_t length) {
    NodeLuaContext *context = nodellm_lua_context(L);
    size_t room = context->outputLimit - buffer->length;
    if (length > room) {
        memcpy(buffer->data + buffer->length, text, room);
        buffer->length += room;
        context->result->truncated = 1;
        nodellm_lua_abort(context);
    }
    memcpy(buffer->data + buffer->length, text, length);
    buffer->length += length;
}

static int luaPrint(lua_State *L) {
    NodeLuaBuffer *out = &nodellm_lua_context(L)->result->stdoutBuffer;
    int count = lua_gettop(L);
    for (int i = 1; i <= count; i++) {
        size_t length = 0;
        const char *text = luaL_tolstring(L, i, &length);
        if (i > 1) nodellm_lua_write(L, out, "\t", 1);
        nodellm_lua_write(L, out, text, length);
        lua_pop(L, 1);
    }
    nodellm_lua_write(L, out, "\n", 1);
    return 0;
}

static int luaWrite(lua_State *L) {
    NodeLuaBuffer *out = &nodellm_lua_context(L)->result->stdoutBuffer;
    int count = lua_gettop(L);
    for (int i = 1; i <= count; i++) {
        size_t length = 0;
        const char *text = luaL_checklstring(L, i, &length);
        nodellm_lua_write(L, out, text, length);
    }
    return 0;
}

// Pushes the next line of stdin; keeps the newline when keepNewline is set.
static void readLine(NodeLuaContext *context, lua_State *L, int keepNewline) {
    const char *start = context->input + context->inputOffset;
    size_t remaining = context->inputLength - context->inputOffset;
    if (remaining == 0) { lua_pushnil(L); return; }
    const char *newline = memchr(start, '\n', remaining);
    size_t contentLength = newline ? (size_t)(newline - start) : remaining;
    size_t consumed = newline ? contentLength + 1 : remaining;
    lua_pushlstring(L, start, keepNewline && newline ? contentLength + 1 : contentLength);
    context->inputOffset += consumed;
}

static void readCount(NodeLuaContext *context, lua_State *L, lua_Integer count) {
    size_t remaining = context->inputLength - context->inputOffset;
    if (remaining == 0 && count > 0) { lua_pushnil(L); return; }
    size_t wanted = count < 0 ? 0 : (size_t)count;
    size_t length = wanted < remaining ? wanted : remaining;
    lua_pushlstring(L, context->input + context->inputOffset, length);
    context->inputOffset += length;
}

static int inSet(char character, const char *set) { return character && strchr(set, character) != NULL; }

static void readAll(NodeLuaContext *context, lua_State *L) {
    size_t length = context->inputLength - context->inputOffset;
    lua_pushlstring(L, context->input + context->inputOffset, length);
    context->inputOffset = context->inputLength;
}

// Reads a number token; the buffer keeps the parse bounded to 64 characters.
static void readNumber(NodeLuaContext *context, lua_State *L) {
    char token[65];
    size_t length = 0;
    while (context->inputOffset < context->inputLength && inSet(context->input[context->inputOffset], " \t\r\n")) context->inputOffset++;
    while (context->inputOffset < context->inputLength && length < sizeof(token) - 1 &&
           inSet(context->input[context->inputOffset], "0123456789+-.xXeEpPabcdefABCDEF")) {
        token[length++] = context->input[context->inputOffset++];
    }
    token[length] = 0;
    if (length == 0 || !lua_stringtonumber(L, token)) lua_pushnil(L);
}

static void readFormat(NodeLuaContext *context, lua_State *L, int index) {
    if (lua_type(L, index) == LUA_TNUMBER) { readCount(context, L, luaL_checkinteger(L, index)); return; }
    const char *format = luaL_checkstring(L, index);
    if (*format == '*') format++;
    switch (*format) {
        case 'l': readLine(context, L, 0); return;
        case 'L': readLine(context, L, 1); return;
        case 'a': readAll(context, L); return;
        case 'n': readNumber(context, L); return;
        default: luaL_argerror(L, index, "invalid format");
    }
}

static int luaRead(lua_State *L) {
    NodeLuaContext *context = nodellm_lua_context(L);
    int count = lua_gettop(L);
    if (count == 0) { readLine(context, L, 0); return 1; }
    int results = 0;
    for (int i = 1; i <= count; i++) {
        readFormat(context, L, i);
        results++;
        if (lua_isnil(L, -1)) break;
    }
    return results;
}

void nodellm_lua_open_io(lua_State *L) {
    lua_pushcfunction(L, luaPrint);
    lua_setglobal(L, "print");
    lua_newtable(L);
    lua_pushcfunction(L, luaWrite);
    lua_setfield(L, -2, "write");
    lua_pushcfunction(L, luaRead);
    lua_setfield(L, -2, "read");
    lua_setglobal(L, "io");
}

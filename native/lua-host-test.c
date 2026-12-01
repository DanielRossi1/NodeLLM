#define _POSIX_C_SOURCE 200809L
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <time.h>
#include "lua-runtime.h"
#include "sandbox-modules.h"

#define CAPACITY 65536
static char stdoutData[CAPACITY], stderrData[CAPACITY];
static int failures, passes;

static NodeLuaResult runCode(const char *code, const char *input, NodeLuaLimits limits) {
    NodeLuaResult result = {{stdoutData, CAPACITY, 0}, {stderrData, CAPACITY, 0}, -9, -9, -9};
    int status = nodellm_lua_run(code, strlen(code), input, input ? strlen(input) : 0, &limits, &result, NULL);
    if (status != 0) { printf("FAIL run returned %d\n", status); failures++; result.exitCode = -2; }
    stdoutData[result.stdoutBuffer.length] = 0;
    stderrData[result.stderrBuffer.length] = 0;
    return result;
}

static NodeLuaLimits defaults(void) {
    NodeLuaLimits limits = {8u * 1024 * 1024, 2000, 4096};
    return limits;
}

static void check(const char *name, int ok) {
    if (ok) passes++;
    else { failures++; printf("FAIL %s\n", name); }
}

// Exact stdout and exit code; stderr must contain stderrPart when given.
static void expectRun(const char *name, const char *code, const char *input, const char *expectedOut,     int expectedExit, const char *stderrPart) {
    NodeLuaResult result = runCode(code, input, defaults());
    int outputOk = strcmp(stdoutData, expectedOut) == 0;
    int stderrOk = !stderrPart || strstr(stderrData, stderrPart) != NULL;
    if (!outputOk || !stderrOk || result.exitCode != expectedExit || result.timedOut || result.truncated) {
        printf("  %s: stdout=[%s] stderr=[%s] exit=%d\n", name, stdoutData, stderrData, result.exitCode);
    }
    check(name, outputOk && stderrOk && result.exitCode == expectedExit && !result.timedOut && !result.truncated);
}

static double elapsedSeconds(struct timespec start) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (now.tv_sec - start.tv_sec) + (now.tv_nsec - start.tv_nsec) / 1e9;
}

static void testLanguage(void) {
    expectRun("arithmetic", "print(1+2, 7//2, 2^10, 10%3)", NULL, "3\t3\t1024.0\t1\n", 0, NULL);
    expectRun("strings", "print(('abc'):upper(), #'héllo', string.rep('ab',3,'-'))", NULL, "ABC\t6\tab-ab-ab\n", 0, NULL);
    expectRun("tables", "local t={5,3,9} table.sort(t) print(table.concat(t,','))", NULL, "3,5,9\n", 0, NULL);
    expectRun("closures", "local function mk() local n=0 return function() n=n+1 return n end end local f=mk() f() print(f())", NULL, "2\n", 0, NULL);
    expectRun("coroutines", "local co=coroutine.wrap(function(a) local b=coroutine.yield(a+1) print('got',b) end) print(co(1)) co(9)", NULL, "2\ngot\t9\n", 0, NULL);
    expectRun("format", "print(string.format('%5.2f|%d|%s', 3.14159, 42, 'ok'))", NULL, " 3.14|42|ok\n", 0, NULL);
    expectRun("utf8", "print(utf8.len('àè'), utf8.char(128640))", NULL, "2\t\xf0\x9f\x9a\x80\n", 0, NULL);
    expectRun("pcall", "print(pcall(function() error('boom') end))", NULL, "false\tscript:1: boom\n", 0, NULL);
    expectRun("io.write", "io.write('a', 1, '\\n')", NULL, "a1\n", 0, NULL);
    expectRun("stdin lines", "local a=io.read() local b=io.read('a') print(a,'|',b)", "hello\nworld\n", "hello\t|\tworld\n\n", 0, NULL);
    expectRun("stdin count and number", "print(io.read(3), io.read('n'), io.read('l'))", "abc 42 tail\n", "abc\t42\t tail\n", 0, NULL);
    expectRun("text load", "print(load('return 1+1')())", NULL, "2\n", 0, NULL);
    expectRun("binary load denied", "print(load('\\27Lua', 'x', 'bt'))", NULL, "nil\tbinary chunks are not allowed\n", 0, NULL);
    expectRun("os time clock date", "print(os.time() > 0, type(os.clock()), type(os.date('%Y')))", NULL, "true\tnumber\tstring\n", 0, NULL);
    expectRun("syntax error", "x = = 1", NULL, "", 1, "script:1:");
    expectRun("traceback", "local function f() error('bad') end f()", NULL, "", 1, "stack traceback:");
}

static void testDenied(void) {
    expectRun("os.execute denied", "print(os.execute)", NULL, "nil\n", 0, NULL);
    expectRun("io.open denied", "print(io.open, io.popen, io.lines)", NULL, "nil\tnil\tnil\n", 0, NULL);
    expectRun("require denied", "print(require, package, loadfile, dofile)", NULL, "nil\tnil\tnil\tnil\n", 0, NULL);
    expectRun("debug denied", "print(debug, string.dump, warn, os.getenv, os.exit, os.remove)", NULL, "nil\tnil\tnil\tnil\tnil\tnil\n", 0, NULL);
    expectRun("gc finalizer denied", "setmetatable({}, {__gc=function() end})", NULL, "", 1, "__gc metamethods are not allowed");
}

static void testLimits(void) {
    NodeLuaResult result = runCode("while true do end", NULL, (NodeLuaLimits){8u*1024*1024, 200, 4096});
    check("infinite loop times out", result.timedOut == 1 && result.exitCode == 1);
    result = runCode("while true do pcall(function() while true do end end) end", NULL, (NodeLuaLimits){8u*1024*1024, 200, 4096});
    check("pcall cannot catch timeout", result.timedOut == 1 && result.exitCode == 1);
    result = runCode("local co=coroutine.create(function() while true do end end) print(coroutine.resume(co))", NULL, (NodeLuaLimits){8u*1024*1024, 200, 4096});
    check("coroutine loop times out", result.timedOut == 1 && result.exitCode == 1);
    result = runCode("print(pcall(string.rep, 'x', 1 << 40))", NULL, defaults());
    check("huge string is an error, not a crash", result.exitCode == 0 && result.timedOut == 0);
    struct timespec start;
    clock_gettime(CLOCK_MONOTONIC, &start);
    result = runCode("while true do end", NULL, (NodeLuaLimits){8u*1024*1024, 300, 4096});
    check("timeout returns promptly", elapsedSeconds(start) < 3.0);
    result = runCode("local t={} while true do t[#t+1]=string.rep('x',4096) end", NULL, (NodeLuaLimits){1024*1024, 5000, 4096});
    check("memory bomb hits heap cap", result.exitCode == 1 && result.timedOut == 0 && strstr(stderrData, "not enough memory") != NULL);
    result = runCode("for i=1,100000 do print('0123456789') end", NULL, defaults());
    check("output cap truncates", result.truncated == 1 && result.exitCode == 1 && result.stdoutBuffer.length == 4096);
    result = runCode("io.write(string.rep('e', 5000))", NULL, defaults());
    check("output cap on io.write", result.truncated == 1 && result.stdoutBuffer.length == 4096);
    NodeLuaLimits tiny = {1024, 1000, 4096};
    NodeLuaResult bad = {{stdoutData, CAPACITY, 0}, {stderrData, CAPACITY, 0}, 0, 0, 0};
    check("heap too small to create state", nodellm_lua_run("print(1)", 8, NULL, 0, &tiny, &bad, NULL) == -1);
    NodeLuaLimits overflow = {8u*1024*1024, 1000, CAPACITY + 1};
    check("output cap above buffer rejected", nodellm_lua_run("print(1)", 8, NULL, 0, &overflow, &bad, NULL) == -1);
    check("null code with length rejected", nodellm_lua_run(NULL, 5, NULL, 0, &overflow, &bad, NULL) == -1);
}

static char frame[8192];

// Runs [code] as the project file [entry] with the given project files (name, text pairs, ending with NULL) and checks the result.
static void expectProject(const char *name, const char *entry, const char *code, const char *expectedOut, int expectedExit, ...) {
    size_t at = (size_t)snprintf(frame, sizeof frame, "0 %zu\n%s", strlen(entry), entry);
    va_list files;
    va_start(files, expectedExit);
    for (const char *file = va_arg(files, const char *); file; file = va_arg(files, const char *)) {
        const char *text = va_arg(files, const char *);
        at += (size_t)snprintf(frame + at, sizeof frame - at, "%zu %zu\n%s%s", strlen(file), strlen(text), file, text);
    }
    va_end(files);
    NodeModules modules;
    check("project frame parses", nodellm_modules_parse(frame, at, &modules) == 0);
    NodeLuaResult result = {{stdoutData, CAPACITY, 0}, {stderrData, CAPACITY, 0}, -9, -9, -9};
    NodeLuaLimits limits = {8u * 1024 * 1024, 2000, 4096};
    int status = nodellm_lua_run(code, strlen(code), NULL, 0, &limits, &result, &modules);
    stdoutData[result.stdoutBuffer.length] = 0;
    stderrData[result.stderrBuffer.length] = 0;
    int ok = status == 0 && strcmp(stdoutData, expectedOut) == 0 && result.exitCode == expectedExit;
    if (!ok) printf("  %s: stdout=[%s] stderr=[%s] exit=%d\n", name, stdoutData, stderrData, result.exitCode);
    check(name, ok);
}

static void testModules(void) {
    expectProject("require from the project root", "tests/main.lua", "print(require('utils').somma(2,3))", "5\n", 0, "utils.lua", "return {somma=function(a,b) return a+b end}\n", NULL);
    expectProject("require from the entry directory", "tests/main.lua", "print(require('helper').V)", "4\n", 0, "tests/helper.lua", "return {V=4}\n", NULL);
    expectProject("init.lua package and dotted submodule", "main.lua", "local p=require('pkg') print(p.X, require('pkg.sub').Y)", "7\t8\n", 0, "pkg/init.lua", "return {X=7}\n", "pkg/sub.lua", "return {Y=8}\n", NULL);
    expectProject("a module runs once", "main.lua", "require('once') require('once') print('done')", "loaded\ndone\n", 0, "once.lua", "print('loaded')\nreturn true\n", NULL);
    expectProject("missing module is refused", "main.lua", "require('nothere')", "", 1, "helper.lua", "return 1\n", NULL);
    expectProject("module syntax error fails", "main.lua", "require('bad')", "", 1, "bad.lua", "local = 1\n", NULL);
    expectProject("require without a matching file is refused", "main.lua", "print(pcall(require, 'utils'))", "false\tmodule 'utils' not found:\n\tno project file for 'utils'\n", 0, NULL);
}

int main(void) {
    testLanguage();
    testDenied();
    testLimits();
    testModules();
    if (failures) { printf("Lua host checks failed: %d failures, %d passed\n", failures, passes); return 1; }
    printf("Lua host checks passed: %d checks (language, denied APIs, timeout, heap cap, output cap, argument validation)\n", passes);
    return 0;
}

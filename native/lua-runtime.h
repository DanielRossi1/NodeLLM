#pragma once
#include <stddef.h>
#include "sandbox-modules.h"

// Limits enforced for one run. outputBytes caps stdout and stderr separately.
typedef struct {
    size_t heapBytes;       // hard cap on every Lua allocation (allocator-enforced)
    unsigned timeoutMillis; // wall-clock limit for the whole run, including close
    size_t outputBytes;     // cap per stream; reaching it stops the script (truncated)
} NodeLuaLimits;

// Caller-owned output storage. capacity must be at least limits->outputBytes.
typedef struct {
    char *data;
    size_t capacity;
    size_t length;
} NodeLuaBuffer;

typedef struct {
    NodeLuaBuffer stdoutBuffer;
    NodeLuaBuffer stderrBuffer;
    int exitCode;   // 0 = finished normally; 1 = Lua error or sandbox limit
    int timedOut;   // 1 = stopped by timeoutMillis
    int truncated;  // 1 = a stream reached outputBytes and the script was stopped
} NodeLuaResult;

// `modules` is the project frame of a Work path run (NULL or empty for plain code): `require` finds those files only.
// Runs UTF-8 or byte source `code` with `input` as stdin. Returns 0 when the run
// executed (check result for script errors and limits) and -1 for invalid arguments
// or when the Lua state cannot be created within heapBytes. Result buffers are
// filled from length 0; no host file, network or process resource is reachable.
int nodellm_lua_run(const char *code, size_t codeLength, const char *input, size_t inputLength,
                    const NodeLuaLimits *limits, NodeLuaResult *result, const NodeModules *modules);

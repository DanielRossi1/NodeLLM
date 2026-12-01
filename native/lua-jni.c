#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "lua-runtime.h"
#include "sandbox-frame-jni.h"
#include "sandbox-jni-protocol.h"

#define LUA_HEAP_BYTES ((size_t)16 * 1024 * 1024)
#define LUA_TIMEOUT_MILLIS 2000u

JNIEXPORT jstring JNICALL Java_nodellm_android_SandboxLuaNative_run(JNIEnv *env, jobject instance, jbyteArray bytes, jbyteArray frameBytes) {
    (void)instance;
    size_t length = 0;
    const char *message = NULL;
    char *source = nodellm_sandbox_read_source(env, bytes, &length, &message);
    if (!source) return message ? nodellm_sandbox_fail(env, message) : NULL;
    char *frame = NULL;
    size_t frameLength = 0;
    NodeModules modules;
    const char *frameMessage = nodellm_sandbox_read_frame(env, frameBytes, &frame, &frameLength, &modules);
    if (frameMessage) { free(source); free(frame); return nodellm_sandbox_fail(env, frameMessage); }
    char out[NODELLM_SANDBOX_OUTPUT_BYTES], err[NODELLM_SANDBOX_OUTPUT_BYTES];
    NodeLuaResult result = {{out, sizeof out, 0}, {err, sizeof err, 0}, 0, 0, 0};
    NodeLuaLimits limits = {LUA_HEAP_BYTES, LUA_TIMEOUT_MILLIS, NODELLM_SANDBOX_OUTPUT_BYTES};
    int status = nodellm_lua_run(source, length, NULL, 0, &limits, &result, modules.count ? &modules : NULL);
    free(source);
    free(frame);
    if (status != 0) return nodellm_sandbox_fail(env, "Lua runtime could not start within its memory limit");
    nodellm_sandbox_mask_separator(out, result.stdoutBuffer.length);
    nodellm_sandbox_mask_separator(err, result.stderrBuffer.length);
    int ok = result.exitCode == 0 && !result.timedOut;
    return nodellm_sandbox_reply(env, ok, out, result.stdoutBuffer.length, err, result.stderrBuffer.length);
}

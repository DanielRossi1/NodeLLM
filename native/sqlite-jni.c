#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "sqlite-runtime.h"
#include "sandbox-jni-protocol.h"

#define SQLITE_HEAP_BYTES ((size_t)16 * 1024 * 1024)
#define SQLITE_TIMEOUT_MILLIS 2000u

JNIEXPORT jstring JNICALL Java_nodellm_android_SandboxSqliteNative_run(JNIEnv *env, jobject instance, jbyteArray bytes) {
    (void)instance;
    size_t length = 0;
    const char *message = NULL;
    char *source = nodellm_sandbox_read_source(env, bytes, &length, &message);
    if (!source) return message ? nodellm_sandbox_fail(env, message) : NULL;
    char out[NODELLM_SANDBOX_OUTPUT_BYTES], err[NODELLM_SANDBOX_OUTPUT_BYTES];
    SqliteResult result = {out, sizeof out, 0, err, sizeof err, 0, 0, 0, 0};
    SqliteLimits limits = {NODELLM_SANDBOX_SOURCE_BYTES, 0, SQLITE_HEAP_BYTES, SQLITE_TIMEOUT_MILLIS};
    int status = nodellm_sqlite_run(source, length, NULL, 0, &limits, &result);
    free(source);
    if (status != NODELLM_SQLITE_OK) return nodellm_sandbox_fail(env, "SQLite runtime could not start");
    nodellm_sandbox_mask_separator(out, result.stdout_length);
    nodellm_sandbox_mask_separator(err, result.stderr_length);
    int ok = result.exit_code == 0;
    return nodellm_sandbox_reply(env, ok, out, result.stdout_length, err, result.stderr_length);
}

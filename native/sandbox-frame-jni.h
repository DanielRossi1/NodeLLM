#pragma once
/* JNI copy of the project frame of a path run (see sandbox-modules.h), shared by the Python and Lua adapters. */
#include <jni.h>
#include <stdlib.h>
#include "sandbox-modules.h"

/*
 * Copies the project frame of a path run into [frame] (NULL when empty) and parses it into [modules]. Returns NULL on success,
 * or a rejection text for an oversized or malformed frame. [modules]->count is 0 for an empty frame.
 */
static const char *nodellm_sandbox_read_frame(JNIEnv *env, jbyteArray bytes, char **frame, size_t *length, NodeModules *modules) {
    jsize size = bytes ? (*env)->GetArrayLength(env, bytes) : 0;
    *frame = NULL;
    *length = (size_t)size;
    modules->count = 0;
    if (size == 0) return NULL;
    if (size > NODELLM_MODULE_FRAME_BYTES) return "Project files for this run are too large";
    *frame = malloc((size_t)size + 1);
    if (!*frame) return "Sandbox memory is not available";
    (*env)->GetByteArrayRegion(env, bytes, 0, size, (jbyte *)*frame);
    if (nodellm_modules_parse(*frame, *length, modules) != 0) return "Project files for this run are malformed";
    return NULL;
}

#pragma once
/*
 * Shared JNI protocol for the sandbox adapters (lua-jni.c, sqlite-jni.c). The reply is UTF-8 text: the first line is
 * OK or ERROR, then stdout, U+001E (byte 0x1E), stderr. The gateway (SandboxResult.parse) splits on that separator.
 */
#include <jni.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#define NODELLM_SANDBOX_SOURCE_BYTES 32768
#define NODELLM_SANDBOX_OUTPUT_BYTES 16384
#define NODELLM_SANDBOX_SEPARATOR 0x1E

/* Replaces the separator byte inside user output so the gateway cannot split a stream at the wrong place. */
static void nodellm_sandbox_mask_separator(char *text, size_t length) {
    for (size_t i = 0; i < length; i++) {
        if (text[i] == NODELLM_SANDBOX_SEPARATOR) text[i] = 0x1F;
    }
}

/* Builds the reply string. Output longer than the protocol capacity must already be cut by the caller. */
static jstring nodellm_sandbox_reply(JNIEnv *env, int ok, const char *out, size_t outLength, const char *err, size_t errLength) {
    const char *header = ok ? "OK\n" : "ERROR\n";
    jsize headerLength = (jsize)strlen(header);
    jbyte separator = NODELLM_SANDBOX_SEPARATOR;
    jbyteArray data = (*env)->NewByteArray(env, headerLength + (jsize)outLength + 1 + (jsize)errLength);
    if (!data) return NULL;
    (*env)->SetByteArrayRegion(env, data, 0, headerLength, (const jbyte *)header);
    (*env)->SetByteArrayRegion(env, data, headerLength, (jsize)outLength, (const jbyte *)out);
    (*env)->SetByteArrayRegion(env, data, headerLength + (jsize)outLength, 1, &separator);
    (*env)->SetByteArrayRegion(env, data, headerLength + (jsize)outLength + 1, (jsize)errLength, (const jbyte *)err);
    jclass strings = (*env)->FindClass(env, "java/lang/String");
    jmethodID constructor = (*env)->GetMethodID(env, strings, "<init>", "([BLjava/lang/String;)V");
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    return (jstring)(*env)->NewObject(env, strings, constructor, data, charset);
}

/* Error reply with the message on stderr, for rejections before the runtime starts. */
static jstring nodellm_sandbox_fail(JNIEnv *env, const char *message) {
    return nodellm_sandbox_reply(env, 0, "", 0, message, strlen(message));
}

/*
 * Copies the source into a malloc'd, NUL-terminated buffer. Returns NULL with *message set (a rejection text) for empty or
 * oversized source and allocation failure; returns NULL with *message NULL when a JNI exception is pending.
 */
static char *nodellm_sandbox_read_source(JNIEnv *env, jbyteArray bytes, size_t *length, const char **message) {
    jsize size = (*env)->GetArrayLength(env, bytes);
    *message = NULL;
    if (size < 1 || size > NODELLM_SANDBOX_SOURCE_BYTES) {
        *message = "Source must be 1 to 32768 bytes";
        return NULL;
    }
    char *source = malloc((size_t)size + 1);
    if (!source) {
        *message = "Sandbox memory is not available";
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, bytes, 0, size, (jbyte *)source);
    if ((*env)->ExceptionCheck(env)) {
        free(source);
        return NULL;
    }
    source[size] = '\0';
    *length = (size_t)size;
    return source;
}

#pragma once
/*
 * Project frame of a Work path run, shared by the Python, Lua and JavaScript sandbox adapters. Records are
 * "<nameBytes> <sourceBytes>\n<name><source>" with decimal byte counts. The first record has an empty name and its source is
 * the entry file path; later records are project files (name = project path). An empty frame means no project: plain code.
 * Written to be valid C and C++; the gateway builds the frame (SandboxModules.frame).
 */
#include <stddef.h>
#include <string.h>

#define NODELLM_MODULE_RECORDS 130
#define NODELLM_MODULE_FRAME_BYTES (256 * 1024 + 4096)

typedef struct {
    const char *name;
    size_t nameLength;
    const char *source;
    size_t sourceLength;
} NodeModule;

typedef struct {
    NodeModule records[NODELLM_MODULE_RECORDS];
    size_t count;
} NodeModules;

/* Reads one decimal number ending at [terminator]; advances [cursor] past the terminator. Returns 0 on malformed input. */
static inline int nodellm_modules_number(const char *frame, size_t length, size_t *cursor, char terminator, size_t *value) {
    size_t position = *cursor, number = 0;
    int digits = 0;
    while (position < length && frame[position] >= '0' && frame[position] <= '9') {
        if (number > (size_t)1000000000) return 0;
        number = number * 10 + (size_t)(frame[position] - '0');
        position++; digits++;
    }
    if (!digits || position >= length || frame[position] != terminator) return 0;
    *value = number;
    *cursor = position + 1;
    return 1;
}

/* Parses a whole frame. Returns 0 with out->count set, or -1 for a malformed or oversized frame (the runtime then refuses the run). */
static inline int nodellm_modules_parse(const char *frame, size_t length, NodeModules *out) {
    size_t cursor = 0;
    out->count = 0;
    if (length > NODELLM_MODULE_FRAME_BYTES) return -1;
    while (cursor < length) {
        size_t nameLength = 0, sourceLength = 0;
        if (out->count >= NODELLM_MODULE_RECORDS) return -1;
        if (!nodellm_modules_number(frame, length, &cursor, ' ', &nameLength)) return -1;
        if (!nodellm_modules_number(frame, length, &cursor, '\n', &sourceLength)) return -1;
        if (nameLength > length - cursor || sourceLength > length - cursor - nameLength) return -1;
        NodeModule *record = &out->records[out->count++];
        record->name = frame + cursor;
        record->nameLength = nameLength;
        record->source = frame + cursor + nameLength;
        record->sourceLength = sourceLength;
        cursor += nameLength + sourceLength;
    }
    return 0;
}

/* Exact lookup by project path. The entry record (empty name) never matches. */
static inline const NodeModule *nodellm_modules_find(const NodeModules *modules, const char *name, size_t length) {
    for (size_t index = 1; index < modules->count; index++) {
        const NodeModule *record = &modules->records[index];
        if (record->nameLength == length && (length == 0 || memcmp(record->name, name, length) == 0)) return record;
    }
    return NULL;
}

/* Directory part of the entry path ("" for a file at the root): the first place a module is searched. */
static inline size_t nodellm_modules_entry_dir_length(const NodeModules *modules) {
    if (modules->count == 0) return 0;
    const NodeModule *entry = &modules->records[0];
    for (size_t index = entry->sourceLength; index > 0; index--) {
        if (entry->source[index - 1] == '/') return index - 1;
    }
    return 0;
}

/* Writes "<dir>/<name>" ("<name>" when dir is empty) with a terminating NUL. Returns its length, or 0 when it does not fit. */
static inline size_t nodellm_modules_join(char *out, size_t capacity, const char *dir, size_t dirLength, const char *name, size_t nameLength) {
    size_t total = dirLength ? dirLength + 1 + nameLength : nameLength, at = 0;
    if (total + 1 > capacity) return 0;
    if (dirLength) {
        memcpy(out, dir, dirLength);
        at = dirLength;
        out[at++] = '/';
    }
    memcpy(out + at, name, nameLength);
    out[total] = 0;
    return total;
}

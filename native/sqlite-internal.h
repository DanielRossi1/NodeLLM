#pragma once
#include <stddef.h>
#include <sqlite3.h>
#include "sqlite-runtime.h"

typedef enum { RUN_ABORT_NONE = 0, RUN_ABORT_TIMEOUT, RUN_ABORT_OUTPUT } RunAbort;

typedef struct {
    char *buffer;
    size_t capacity, length;
    int overflowed;
} SqliteStream;

typedef struct {
    SqliteStream out, err;
    const SqliteLimits *limits;
    const char *stdin_text;
    size_t stdin_length;
    long long deadline_ms;
    RunAbort abort;
    int failed;
} SqliteRun;

/* sqlite-guard.c: policy, limits and the stdin_text() function. */
long long sqlite_now_ms(void);
int sqlite_guard_open(sqlite3 **database, SqliteRun *run);
void sqlite_guard_close(sqlite3 *database);

/* sqlite-print.c: bounded output and readable result tables. */
void sqlite_emit(SqliteRun *run, SqliteStream *stream, const char *text, size_t length);
int sqlite_print_statement(SqliteRun *run, sqlite3_stmt *statement);

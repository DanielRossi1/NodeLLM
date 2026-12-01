#include <ctype.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>
#include "sqlite-internal.h"

#define ERROR_LINE_CHARS 200

static void write_message(SqliteRun *run, const char *text) {
    sqlite_emit(run, &run->err, text, strlen(text));
    sqlite_emit(run, &run->err, "\n", 1);
    run->failed = 1;
}

static size_t line_number(const char *code, size_t offset) {
    size_t line = 1;
    for (size_t i = 0; i < offset; i++) {
        if (code[i] == '\n') line++;
    }
    return line;
}

/* Reports the line where the failing statement starts, followed by that line of source. */
static void report_error(SqliteRun *run, sqlite3 *db, const char *code, size_t length, size_t offset, int rc) {
    char reason[160], message[512];
    const char *text = sqlite3_errmsg(db);
    size_t end = offset;
    if (run->abort == RUN_ABORT_TIMEOUT) {
        snprintf(reason, sizeof reason, "execution time limit exceeded (%u ms)", run->limits->timeout_ms);
        text = reason;
    } else if (run->abort == RUN_ABORT_OUTPUT) {
        text = "output limit exceeded";
    } else if (!text) {
        text = sqlite3_errstr(rc);
    }
    while (end < length && code[end] != '\n') end++;
    if (end - offset > ERROR_LINE_CHARS) end = offset + ERROR_LINE_CHARS;
    int size = snprintf(message, sizeof message, "Error at line %zu: %s\n  %.*s",
                        line_number(code, offset), text, (int)(end - offset), code + offset);
    if (size < 0) size = 0;
    if ((size_t)size >= sizeof message) size = (int)sizeof message - 1;
    sqlite_emit(run, &run->err, message, (size_t)size);
    sqlite_emit(run, &run->err, "\n", 1);
    run->failed = 1;
}

static void run_statements(SqliteRun *run, sqlite3 *db, const char *code, size_t length) {
    size_t offset = 0;
    while (!run->failed) {
        while (offset < length && isspace((unsigned char)code[offset])) offset++;
        if (offset == length || run->abort != RUN_ABORT_NONE) break;
        sqlite3_stmt *statement = NULL;
        const char *tail = NULL;
        int rc = sqlite3_prepare_v2(db, code + offset, (int)(length - offset), &statement, &tail);
        if (rc != SQLITE_OK) {
            report_error(run, db, code, length, offset, rc);
            break;
        }
        if (!statement) { /* Comment-only text: skip to the tail. */
            if (!tail || (size_t)(tail - code) <= offset) break;
            offset = (size_t)(tail - code);
            continue;
        }
        rc = sqlite_print_statement(run, statement);
        if (rc != SQLITE_DONE) report_error(run, db, code, length, offset, rc);
        sqlite3_finalize(statement);
        offset = (size_t)(tail - code);
    }
    if (run->abort != RUN_ABORT_NONE && !run->failed) report_error(run, db, code, length, offset, SQLITE_INTERRUPT);
}

static int rejected_input(SqliteRun *run, const char *code, size_t code_length, size_t stdin_length) {
    char message[160];
    const SqliteLimits *limits = run->limits;
    if (memchr(code, 0, code_length)) {
        write_message(run, "SQL source contains a NUL byte");
    } else if (code_length > limits->max_source_bytes) {
        snprintf(message, sizeof message, "SQL source exceeds the limit of %zu bytes", limits->max_source_bytes);
        write_message(run, message);
    } else if (stdin_length > limits->max_stdin_bytes) {
        snprintf(message, sizeof message, "stdin exceeds the limit of %zu bytes", limits->max_stdin_bytes);
        write_message(run, message);
    } else {
        return 0;
    }
    return 1;
}

static void finish(SqliteResult *result, const SqliteRun *run) {
    result->stdout_length = run->out.length;
    result->stderr_length = run->err.length;
    result->exit_code = run->failed ? 1 : 0;
    result->timed_out = run->abort == RUN_ABORT_TIMEOUT;
    result->truncated = run->out.overflowed || run->err.overflowed;
}

int nodellm_sqlite_run(const char *code, size_t code_length, const char *stdin_text,
                       size_t stdin_length, const SqliteLimits *limits, SqliteResult *result) {
    SqliteRun run;
    sqlite3 *database = NULL;
    if (!result || !limits || (!code && code_length) || (!stdin_text && stdin_length) ||
        (result->stdout_capacity && !result->stdout_buffer) ||
        (result->stderr_capacity && !result->stderr_buffer) || limits->memory_bytes == 0 ||
        limits->timeout_ms == 0 || limits->max_source_bytes == 0 || limits->max_source_bytes > INT_MAX ||
        stdin_length > INT_MAX) {
        return NODELLM_SQLITE_INVALID_ARGUMENT;
    }
    memset(&run, 0, sizeof run);
    run.out = (SqliteStream){result->stdout_buffer, result->stdout_capacity, 0, 0};
    run.err = (SqliteStream){result->stderr_buffer, result->stderr_capacity, 0, 0};
    run.limits = limits;
    run.stdin_text = stdin_text;
    run.stdin_length = stdin_length;
    run.deadline_ms = sqlite_now_ms() + (long long)limits->timeout_ms;
    if (rejected_input(&run, code, code_length, stdin_length)) {
        finish(result, &run);
        return NODELLM_SQLITE_OK;
    }
    if (sqlite_guard_open(&database, &run) != SQLITE_OK) {
        write_message(&run, "SQLite setup failed");
        finish(result, &run);
        return NODELLM_SQLITE_SETUP_FAILED;
    }
    run_statements(&run, database, code, code_length);
    sqlite_guard_close(database);
    finish(result, &run);
    return NODELLM_SQLITE_OK;
}

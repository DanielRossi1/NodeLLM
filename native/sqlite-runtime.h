#pragma once
#include <stddef.h>

/* Limits applied to one run. Every run gets a fresh ":memory:" database. */
typedef struct {
    size_t max_source_bytes; /* SQL text accepted by one run; must be <= INT_MAX */
    size_t max_stdin_bytes;  /* text exposed by the stdin_text() function */
    size_t memory_bytes;     /* sqlite3_hard_heap_limit64 for the run; must be > 0 */
    unsigned timeout_ms;     /* wall-clock budget enforced by a progress handler; must be > 0 */
} SqliteLimits;

/* Caller-owned output buffers. Output beyond a capacity is dropped and sets truncated. */
typedef struct {
    char *stdout_buffer;
    size_t stdout_capacity;
    size_t stdout_length;
    char *stderr_buffer;
    size_t stderr_capacity;
    size_t stderr_length;
    int exit_code;  /* 0 = all statements succeeded, 1 = SQL, limit or policy failure */
    int timed_out;  /* 1 = timeout_ms exceeded */
    int truncated;  /* 1 = an output capacity or the output limit was reached */
} SqliteResult;

#define NODELLM_SQLITE_OK 0
#define NODELLM_SQLITE_INVALID_ARGUMENT (-1)
#define NODELLM_SQLITE_SETUP_FAILED (-2)

/*
 * Runs `code` (UTF-8, may hold several ';'-separated statements) in a fresh in-memory database.
 * `stdin_text` is readable only through the SQL function stdin_text().
 * Returns NODELLM_SQLITE_OK when the run finished (inspect result->exit_code), or a negative code
 * for invalid arguments or a failed database setup. Not reentrant: call from one thread at a time.
 */
int nodellm_sqlite_run(const char *code, size_t code_length, const char *stdin_text,
                       size_t stdin_length, const SqliteLimits *limits, SqliteResult *result);

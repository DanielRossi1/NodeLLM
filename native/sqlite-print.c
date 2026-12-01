#include <stdio.h>
#include <string.h>
#include "sqlite-internal.h"

void sqlite_emit(SqliteRun *run, SqliteStream *stream, const char *text, size_t length) {
    size_t room = stream->capacity - stream->length;
    size_t count = length <= room ? length : room;
    if (count) memcpy(stream->buffer + stream->length, text, count);
    stream->length += count;
    if (count < length) {
        stream->overflowed = 1;
        if (run->abort == RUN_ABORT_NONE) run->abort = RUN_ABORT_OUTPUT;
    }
}

/* Newlines inside a cell would break the table layout, so they are shown as escapes. */
static void emit_escaped(SqliteRun *run, SqliteStream *stream, const char *text, size_t length) {
    size_t start = 0;
    for (size_t i = 0; i < length; i++) {
        const char *escape = text[i] == '\n' ? "\\n" : text[i] == '\r' ? "\\r" : NULL;
        if (!escape) continue;
        sqlite_emit(run, stream, text + start, i - start);
        sqlite_emit(run, stream, escape, 2);
        start = i + 1;
    }
    sqlite_emit(run, stream, text + start, length - start);
}

static void emit_cell(SqliteRun *run, sqlite3_stmt *statement, int column) {
    char label[48];
    SqliteStream *out = &run->out;
    int type = sqlite3_column_type(statement, column);
    if (type == SQLITE_NULL) {
        sqlite_emit(run, out, "NULL", 4);
    } else if (type == SQLITE_BLOB) {
        int length = snprintf(label, sizeof label, "<blob %d bytes>", sqlite3_column_bytes(statement, column));
        sqlite_emit(run, out, label, (size_t)length);
    } else {
        const unsigned char *text = sqlite3_column_text(statement, column);
        int length = sqlite3_column_bytes(statement, column);
        if (text) emit_escaped(run, out, (const char *)text, (size_t)length);
    }
}

static void emit_header(SqliteRun *run, sqlite3_stmt *statement, int columns) {
    for (int i = 0; i < columns; i++) {
        const char *name = sqlite3_column_name(statement, i);
        if (i) sqlite_emit(run, &run->out, " | ", 3);
        if (name) emit_escaped(run, &run->out, name, strlen(name));
    }
    sqlite_emit(run, &run->out, "\n", 1);
}

/* Returns SQLITE_DONE on success, otherwise the step result that stopped the statement. */
int sqlite_print_statement(SqliteRun *run, sqlite3_stmt *statement) {
    int columns = sqlite3_column_count(statement);
    int rc;
    if (columns > 0) emit_header(run, statement, columns);
    while ((rc = sqlite3_step(statement)) == SQLITE_ROW) {
        if (run->abort != RUN_ABORT_NONE) return SQLITE_INTERRUPT;
        for (int i = 0; i < columns; i++) {
            if (i) sqlite_emit(run, &run->out, " | ", 3);
            emit_cell(run, statement, i);
        }
        sqlite_emit(run, &run->out, "\n", 1);
    }
    return rc;
}

#include <string.h>
#include <time.h>
#include "sqlite-internal.h"

#define PROGRESS_PERIOD_OPS 10000

long long sqlite_now_ms(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (long long)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

/* Read-only pragmas used to inspect schemas; every other pragma can change engine state. */
static int pragma_allowed(const char *name) {
    static const char *const allowed[] = {"table_info", "table_xinfo", "table_list", "index_list",
                                          "index_info", "index_xinfo", "database_list", "foreign_keys"};
    if (!name) return 0;
    for (size_t i = 0; i < sizeof allowed / sizeof allowed[0]; i++) {
        if (strcmp(name, allowed[i]) == 0) return 1;
    }
    return 0;
}

static int authorize(void *unused, int action, const char *first, const char *second,
                     const char *database, const char *trigger) {
    (void)unused; (void)second; (void)database; (void)trigger;
    if (action == SQLITE_ATTACH || action == SQLITE_DETACH) return SQLITE_DENY;
    if (action == SQLITE_PRAGMA && !pragma_allowed(first)) return SQLITE_DENY;
    return SQLITE_OK;
}

static int on_progress(void *context) {
    SqliteRun *run = context;
    if (run->abort != RUN_ABORT_NONE) return 1;
    if (sqlite_now_ms() >= run->deadline_ms) {
        run->abort = RUN_ABORT_TIMEOUT;
        return 1;
    }
    return 0;
}

static void stdin_text_function(sqlite3_context *context, int argc, sqlite3_value **argv) {
    SqliteRun *run = sqlite3_user_data(context);
    (void)argc; (void)argv;
    if (run->stdin_length == 0) {
        sqlite3_result_text(context, "", 0, SQLITE_STATIC);
        return;
    }
    sqlite3_result_text(context, run->stdin_text, (int)run->stdin_length, SQLITE_TRANSIENT);
}

static int configure(sqlite3 *db, SqliteRun *run) {
    int rc = sqlite3_db_config(db, SQLITE_DBCONFIG_DEFENSIVE, 1, NULL);
    if (rc == SQLITE_OK) rc = sqlite3_db_config(db, SQLITE_DBCONFIG_TRUSTED_SCHEMA, 0, NULL);
    if (rc == SQLITE_OK) rc = sqlite3_set_authorizer(db, authorize, NULL);
    if (rc != SQLITE_OK) return rc;
    /* SQLITE_OMIT_LOAD_EXTENSION removes load_extension(); ATTACH is denied above and also capped to 0. */
    sqlite3_limit(db, SQLITE_LIMIT_ATTACHED, 0);
    sqlite3_limit(db, SQLITE_LIMIT_SQL_LENGTH, (int)run->limits->max_source_bytes);
    sqlite3_progress_handler(db, PROGRESS_PERIOD_OPS, on_progress, run);
    return sqlite3_create_function_v2(db, "stdin_text", 0, SQLITE_UTF8, run, stdin_text_function,
                                      NULL, NULL, NULL);
}

int sqlite_guard_open(sqlite3 **database, SqliteRun *run) {
    int rc;
    *database = NULL;
    /* The heap limit is process-wide; sqlite_guard_close restores it to unlimited. */
    sqlite3_hard_heap_limit64((sqlite3_int64)run->limits->memory_bytes);
    rc = sqlite3_open_v2(":memory:", database, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, NULL);
    if (rc == SQLITE_OK) rc = configure(*database, run);
    if (rc != SQLITE_OK) {
        sqlite_guard_close(*database);
        *database = NULL;
    }
    return rc;
}

void sqlite_guard_close(sqlite3 *database) {
    if (database) sqlite3_close_v2(database);
    sqlite3_hard_heap_limit64(0);
}

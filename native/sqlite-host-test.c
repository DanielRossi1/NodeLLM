#include "sqlite-host-support.h"

static void test_relational_features(void) {
    const char *code =
        "CREATE TABLE people(id INTEGER PRIMARY KEY, name TEXT, city_id INTEGER, score REAL);\n"
        "CREATE TABLE cities(id INTEGER PRIMARY KEY, city TEXT);\n"
        "INSERT INTO cities VALUES (1,'Roma'),(2,'Milano');\n"
        "INSERT INTO people(name,city_id,score) VALUES ('Ada',1,9.5),('Bruno',2,7),('Carla',1,NULL);\n"
        "SELECT p.name, c.city, p.score FROM people p JOIN cities c ON c.id=p.city_id ORDER BY p.id;\n"
        "SELECT c.city, count(*) AS n, avg(p.score) AS media FROM people p JOIN cities c ON c.id=p.city_id "
        "GROUP BY c.city ORDER BY c.city;\n"
        "WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<5) SELECT sum(x) AS total FROM n;\n"
        "SELECT name, score, rank() OVER (ORDER BY score DESC) AS posizione FROM people ORDER BY posizione, name;\n";
    const char *expected =
        "name | city | score\nAda | Roma | 9.5\nBruno | Milano | 7.0\nCarla | Roma | NULL\n"
        "city | n | media\nMilano | 1 | 7.0\nRoma | 2 | 9.5\n"
        "total\n15\n"
        "name | score | posizione\nAda | 9.5 | 1\nBruno | 7.0 | 2\nCarla | NULL | 3\n";
    SqliteResult result = execute(code, NULL);
    expect(result.exit_code == 0 && !result.truncated && !result.timed_out, "relational features succeed");
    expect(strcmp(out_text, expected) == 0, "relational output matches exactly");
    result = execute("SELECT count(*) FROM people;", NULL);
    expect(result.exit_code == 1 && strstr(err_text, "no such table: people") != NULL, "each run starts empty");
}

static void test_stdin_and_errors(void) {
    SqliteResult result = execute("SELECT length(stdin_text()) AS n, stdin_text() AS text, NULL AS empty_value, "
                                  "zeroblob(3) AS raw;", "ciao àè");
    expect(result.exit_code == 0, "stdin_text runs");
    expect(strcmp(out_text, "n | text | empty_value | raw\n7 | ciao àè | NULL | <blob 3 bytes>\n") == 0,
           "stdin and value rendering");
    result = execute("SELECT 1 AS uno;\nSELECT * FROM mancante;", NULL);
    expect(result.exit_code == 1 && strcmp(out_text, "uno\n1\n") == 0, "statements before an error still print");
    expect(strstr(err_text, "Error at line 2: no such table: mancante\n  SELECT * FROM mancante;") != NULL,
           "error reports the statement line");
}

static void test_source_and_arguments(void) {
    SqliteLimits limits = default_limits();
    SqliteResult result;
    size_t length = 70000;
    char *big = malloc(length + 1);
    if (!big) return;
    memset(big, ' ', length);
    big[length] = 0;
    result = execute(big, NULL);
    free(big);
    expect(result.exit_code == 1 && strstr(err_text, "exceeds the limit") != NULL, "oversized SQL is rejected");
    memset(&result, 0, sizeof result);
    expect(nodellm_sqlite_run("SELECT 1;", 9, NULL, 0, NULL, &result) == NODELLM_SQLITE_INVALID_ARGUMENT,
           "NULL limits are invalid");
    limits.timeout_ms = 0;
    expect(nodellm_sqlite_run("SELECT 1;", 9, NULL, 0, &limits, &result) == NODELLM_SQLITE_INVALID_ARGUMENT,
           "zero timeout is invalid");
}

int main(void) {
    test_relational_features();
    test_stdin_and_errors();
    test_source_and_arguments();
    run_policy_checks();
    run_limit_checks();
    puts("SQLite host checks passed: relational queries, fresh database, ATTACH/pragma/load_extension denied, "
         "timeout, output cap, heap limit, stdin, error lines, source limit, invalid arguments");
    return 0;
}

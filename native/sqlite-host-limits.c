#include "sqlite-host-support.h"

static void test_timeout_and_output_cap(void) {
    SqliteLimits limits = default_limits();
    SqliteResult result;
    long long start = now_ms();
    limits.timeout_ms = 300;
    result = execute_with("WITH RECURSIVE r(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM r) SELECT count(*) FROM r;",
                          NULL, &limits, OUT_CAPACITY);
    expect(result.timed_out && result.exit_code == 1 && strstr(err_text, "time limit") != NULL, "infinite CTE times out");
    expect(now_ms() - start < 5000, "timeout returns promptly");
    result = execute_with("WITH RECURSIVE r(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM r) SELECT x FROM r;",
                          NULL, &limits, 256);
    expect(result.truncated && result.exit_code == 1 && !result.timed_out, "output capacity stops the run");
    expect(result.stdout_length <= 256, "stdout never exceeds its capacity");
    expect(strstr(err_text, "output limit") != NULL, "output limit is reported on stderr");
}

static void test_heap_limit(void) {
    SqliteLimits limits = default_limits();
    SqliteResult result;
    limits.memory_bytes = 8u * 1024 * 1024;
    /* zeroblob() alone is lazy; hex() materialises the 20 MB value and must hit the heap limit. */
    result = execute_with("SELECT length(hex(zeroblob(20000000)));", NULL, &limits, OUT_CAPACITY);
    expect(result.exit_code == 1 && strstr(err_text, "out of memory") != NULL, "huge allocation hits heap limit");
    result = execute_with("SELECT 1 AS still_working;", NULL, &limits, OUT_CAPACITY);
    expect(result.exit_code == 0 && strcmp(out_text, "still_working\n1\n") == 0, "runtime works after heap limit");
}

void run_limit_checks(void) {
    test_timeout_and_output_cap();
    test_heap_limit();
}

#include <unistd.h>
#include "sqlite-host-support.h"

char out_text[OUT_CAPACITY + 1], err_text[ERR_CAPACITY + 1];

static void test_attach_and_pragma_denied(void) {
    const char *probe = "sqlite-attach-probe.db";
    char code[128];
    SqliteResult result;
    unlink(probe);
    snprintf(code, sizeof code, "ATTACH DATABASE '%s' AS leak; CREATE TABLE leak.t(x);", probe);
    result = execute(code, NULL);
    expect(result.exit_code == 1 && strstr(err_text, "not authorized") != NULL, "ATTACH is denied");
    expect(access(probe, F_OK) != 0, "ATTACH did not create a file");
    result = execute("PRAGMA writable_schema=ON;", NULL);
    expect(result.exit_code == 1 && strstr(err_text, "not authorized") != NULL, "writable_schema pragma is denied");
    result = execute("PRAGMA table_info(sqlite_master);", NULL);
    expect(result.exit_code == 0, "read-only table_info pragma is allowed");
}

static void test_load_extension_denied(void) {
    SqliteResult result = execute("SELECT load_extension('libnodellm-probe.so');", NULL);
    expect(result.exit_code == 1 && strstr(err_text, "load_extension") != NULL, "load_extension is unavailable");
}

void run_policy_checks(void) {
    test_attach_and_pragma_denied();
    test_load_extension_denied();
}

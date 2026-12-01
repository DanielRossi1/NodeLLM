#include <string.h>
#include "python-test-mode.h"
#include "python-modules.h"
#include "python-failure.h"
#include "py/obj.h"
#include "py/runtime.h"

/* Test discovery and the runner call. The runner is Python: pytest._run_tests(globals, describe, unittest) in python-pytest-source.h. */

static int endsWith(const char *text, size_t length, const char *suffix, size_t suffixLength) {
    return length >= suffixLength && memcmp(text + length - suffixLength, suffix, suffixLength) == 0;
}

int nodellm_python_is_test_file(const NodeModules *modules) {
    if (!modules || modules->count == 0) return 0;
    const NodeModule *entry = &modules->records[0];
    size_t start = 0;
    for (size_t index = 0; index < entry->sourceLength; index++) if (entry->source[index] == '/') start = index + 1;
    const char *name = entry->source + start;
    size_t length = entry->sourceLength - start;
    if (!endsWith(name, length, ".py", 3)) return 0;
    size_t stem = length - 3; /* the file name without ".py" */
    if (stem < 5) return 0;
    return memcmp(name, "test_", 5) == 0 || memcmp(name + stem - 5, "_test", 5) == 0;
}

int nodellm_python_run_tests(mp_obj_dict_t *globals) {
    mp_obj_t runner = mp_load_attr(nodellm_python_pytest_module(), qstr_from_str("_run_tests"));
    mp_obj_t arguments[3] = {MP_OBJ_FROM_PTR(globals), nodellm_python_failure_describer(), nodellm_python_unittest_module()};
    return (int)mp_obj_get_int(mp_call_function_n_kw(runner, 3, 0, arguments));
}

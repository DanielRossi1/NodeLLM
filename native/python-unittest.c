#include "python-modules.h"
#include "python-failure.h"
#include "python-unittest-case-source.h"
#include "python-unittest-runner-source.h"
#include "py/objmodule.h"
#include "py/runtime.h"

/*
 * The built-in unittest module (sandbox runs only): TestCase in python-unittest-case-source.h, discovery, report and main() in
 * python-unittest-runner-source.h. The run's state is stored on the module for main(): `_namespace` (the entry file's globals),
 * `_describe` (failure locations) and `_test_file` (test-mode runs: the runner calls the cases, so main() does nothing).
 */
#define UNITTEST_KEY "<unittest>"

mp_obj_t nodellm_python_unittest_module(void) {
    int fresh = 0;
    mp_obj_t module = nodellm_python_builtin_module(UNITTEST_KEY, "unittest", &fresh);
    if (!fresh) return module;
    nodellm_python_builtin_run(module, nodellm_unittest_case_source, sizeof nodellm_unittest_case_source - 1, "unittest.py");
    nodellm_python_builtin_run(module, nodellm_unittest_runner_source, sizeof nodellm_unittest_runner_source - 1, "unittest.py");
    mp_store_attr(module, qstr_from_str("_namespace"), MP_OBJ_FROM_PTR(nodellm_python_modules_entry_globals()));
    mp_store_attr(module, qstr_from_str("_describe"), nodellm_python_failure_describer());
    mp_store_attr(module, qstr_from_str("_test_file"), mp_obj_new_bool(nodellm_python_modules_test_mode()));
    return module;
}

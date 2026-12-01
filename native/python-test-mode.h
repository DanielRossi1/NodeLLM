#pragma once
#include "sandbox-modules.h"
#include "py/obj.h"
/* True when the entry file of a project run is a pytest-style test file: basename test_*.py or *_test.py. */
int nodellm_python_is_test_file(const NodeModules *modules);
/* Runs the test_* functions and the TestCase methods of the module whose globals are given, prints one line per test and a summary.
 * A failure names the entry-file line, its source and the compared values (the failure sources are set for every run).
 * Returns the number of failed tests; a module that sets __test_mode__ = False runs no tests and returns 0. */
int nodellm_python_run_tests(mp_obj_dict_t *globals);

#pragma once
#include "sandbox-modules.h"
#include "py/obj.h"
/* Project modules for `import` in one VM run. begin/end bracket the run; mark is the GC root hook for the module cache. */
void nodellm_python_modules_begin(const NodeModules *modules);
void nodellm_python_modules_mark(void);
void nodellm_python_modules_end(void);
/* The built-in pytest module for the current run (created on first use). */
mp_obj_t nodellm_python_pytest_module(void);
/* The built-in unittest module for the current run (created on first use; python-unittest.c). */
mp_obj_t nodellm_python_unittest_module(void);
/* Built-in modules: created once per run under a key; *fresh asks the caller to run the module source once. */
mp_obj_t nodellm_python_builtin_module(const char *key, const char *name, int *fresh);
void nodellm_python_builtin_run(mp_obj_t module, const char *source, size_t length, const char *path);
/* The entry file's globals (set before the entry runs) and whether the run is a test file (python-test-mode.c). */
void nodellm_python_modules_entry(mp_obj_dict_t *globals);
mp_obj_dict_t *nodellm_python_modules_entry_globals(void);
int nodellm_python_modules_test_mode(void);

#include <string.h>
#include "python-modules.h"
#include "python-pytest-source.h"
#include "python-test-mode.h"
#include "py/builtin.h"
#include "py/compile.h"
#include "py/gc.h"
#include "py/objmodule.h"
#include "py/objstr.h"
#include "py/runtime.h"

/*
 * `import` of project files. The import hook (mp_builtin___import__ in mpconfigport.h) sends a name to the project only when a
 * project file of that name exists; `pytest` is the built-in module; every other name keeps the built-in import (math, json, re
 * ...). Project modules are searched in the entry directory, then the project root; packages use name/__init__.py. Each module
 * runs once, in its own globals.
 */
#define NAME_BYTES 200
#define PATH_BYTES 480
/* Not a valid module name, so a project pytest.py can never collide with the built-in module in the cache. */
#define PYTEST_KEY "<pytest>"

static const NodeModules *modules;
static mp_obj_dict_t *cache;
static mp_obj_dict_t *entryGlobals; /* globals of the entry file, set once it is compiled */

void nodellm_python_modules_begin(const NodeModules *project) {
    modules = project && project->count > 0 ? project : NULL;
    cache = mp_obj_new_dict(0);
}
void nodellm_python_modules_mark(void) { gc_collect_root((void **)&cache, 1); gc_collect_root((void **)&entryGlobals, 1); }
void nodellm_python_modules_end(void) { modules = NULL; cache = NULL; entryGlobals = NULL; }
void nodellm_python_modules_entry(mp_obj_dict_t *globals) { entryGlobals = globals; }
mp_obj_dict_t *nodellm_python_modules_entry_globals(void) { return entryGlobals; }
int nodellm_python_modules_test_mode(void) { return modules != NULL && nodellm_python_is_test_file(modules); }

/* The project record for a dotted name: name.py or name/__init__.py under the entry directory, then the root. */
static const NodeModule *findRecord(const char *dotted, size_t length) {
    char relative[NAME_BYTES];
    if (!modules || length == 0 || length >= sizeof relative) return NULL;
    for (size_t index = 0; index < length; index++) relative[index] = dotted[index] == '.' ? '/' : dotted[index];
    const char *entryDir = modules->records[0].source;
    size_t entryDirLength = nodellm_modules_entry_dir_length(modules);
    const char *suffixes[] = {".py", "/__init__.py"};
    const char *roots[] = {entryDir, ""};
    size_t rootLengths[] = {entryDirLength, 0};
    for (int root = 0; root < 2; root++) {
        if (root == 0 && entryDirLength == 0) continue;
        for (int suffix = 0; suffix < 2; suffix++) {
            char path[PATH_BYTES], candidate[PATH_BYTES];
            size_t suffixLength = strlen(suffixes[suffix]);
            if (length + suffixLength >= sizeof path) continue;
            memcpy(path, relative, length);
            memcpy(path + length, suffixes[suffix], suffixLength);
            size_t total = nodellm_modules_join(candidate, sizeof candidate, roots[root], rootLengths[root], path, length + suffixLength);
            const NodeModule *record = total ? nodellm_modules_find(modules, candidate, total) : NULL;
            if (record) return record;
        }
    }
    return NULL;
}

static mp_obj_t cached(const char *dotted, size_t length) {
    mp_map_elem_t *entry = mp_map_lookup(&cache->map, mp_obj_new_str(dotted, length), MP_MAP_LOOKUP);
    return entry ? entry->value : MP_OBJ_NULL;
}

/* Runs one module's source in the module's own globals and locals, as the built-in import does; both are restored on every exit path. */
static void execute(mp_obj_t module, const char *source, size_t sourceLength, const char *path, size_t pathLength) {
    mp_obj_dict_t *globals = mp_obj_module_get_globals(module);
    mp_obj_dict_t *callerGlobals = mp_globals_get(), *callerLocals = mp_locals_get();
    nlr_buf_t exception;
    mp_globals_set(globals);
    mp_locals_set(globals);
    if (nlr_push(&exception) == 0) {
        mp_lexer_t *lexer = mp_lexer_new_from_str_len(qstr_from_strn(path, pathLength), source, sourceLength, 0);
        mp_parse_compile_execute(lexer, MP_PARSE_FILE_INPUT, globals, globals);
        nlr_pop();
        mp_globals_set(callerGlobals);
        mp_locals_set(callerLocals);
    } else {
        mp_globals_set(callerGlobals);
        mp_locals_set(callerLocals);
        nlr_jump(exception.ret_val);
    }
}

/* Loads a dotted project module once; parents load first and the module becomes an attribute of its parent. */
static mp_obj_t load(const char *dotted, size_t length) {
    mp_obj_t known = cached(dotted, length);
    if (known != MP_OBJ_NULL) return known;
    const NodeModule *record = findRecord(dotted, length);
    const char *dot = NULL;
    for (size_t index = length; index > 0 && !dot; index--) if (dotted[index - 1] == '.') dot = dotted + index - 1;
    mp_obj_t parent = dot ? load(dotted, (size_t)(dot - dotted)) : MP_OBJ_NULL;
    if (!record && !parent) mp_raise_msg_varg(&mp_type_ImportError, MP_ERROR_TEXT("no module named '%q'"), qstr_from_strn(dotted, length));
    mp_obj_t module = mp_obj_new_module(qstr_from_strn(dotted, length));
    mp_map_lookup(&cache->map, mp_obj_new_str(dotted, length), MP_MAP_LOOKUP_ADD_IF_NOT_FOUND)->value = module;
    if (parent != MP_OBJ_NULL) mp_store_attr(parent, qstr_from_strn(dot + 1, length - (size_t)(dot - dotted) - 1), module);
    if (record) execute(module, record->source, record->sourceLength, record->name, record->nameLength);
    return module;
}

/* A built-in module is created once per run under its key; *fresh tells the caller to run its source with nodellm_python_builtin_run. */
mp_obj_t nodellm_python_builtin_module(const char *key, const char *name, int *fresh) {
    mp_obj_t known = cached(key, strlen(key));
    *fresh = known == MP_OBJ_NULL;
    if (!*fresh) return known;
    mp_obj_t module = mp_obj_new_module(qstr_from_str(name));
    mp_map_lookup(&cache->map, mp_obj_new_str(key, strlen(key)), MP_MAP_LOOKUP_ADD_IF_NOT_FOUND)->value = module;
    return module;
}
void nodellm_python_builtin_run(mp_obj_t module, const char *source, size_t length, const char *path) {
    execute(module, source, length, path, strlen(path));
}

/* The built-in pytest module: used by `import pytest` and by the test runner (python-test-mode.c). */
mp_obj_t nodellm_python_pytest_module(void) {
    int fresh = 0;
    mp_obj_t module = nodellm_python_builtin_module(PYTEST_KEY, "pytest", &fresh);
    if (fresh) nodellm_python_builtin_run(module, nodellm_pytest_source, sizeof nodellm_pytest_source - 1, "pytest.py");
    return module;
}

/* The hook behind `import`: project names load from the project, `pytest` is built in, every other name keeps the built-in import. */
mp_obj_t nodellm_python_import(size_t n_args, const mp_obj_t *args) {
    size_t length = 0;
    if (!cache || n_args < 1 || !mp_obj_is_str(args[0]) || (n_args >= 5 && MP_OBJ_SMALL_INT_VALUE(args[4]) != 0)) {
        return mp_builtin___import___default(n_args, args);
    }
    const char *name = mp_obj_str_get_data(args[0], &length);
    if (!findRecord(name, length)) {
        if (length == 6 && memcmp(name, "pytest", 6) == 0) return nodellm_python_pytest_module();
        if (length == 8 && memcmp(name, "unittest", 8) == 0) return nodellm_python_unittest_module();
        return mp_builtin___import___default(n_args, args);
    }
    mp_obj_t module = load(name, length);
    if (n_args >= 4 && mp_obj_is_true(args[3])) return module;
    const char *dot = memchr(name, '.', length);
    return dot ? load(name, (size_t)(dot - name)) : module;
}

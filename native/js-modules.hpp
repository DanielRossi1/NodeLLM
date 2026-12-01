#pragma once
#include <quickjs.h>
#include <string>
#include "sandbox-modules.h"

/* Project modules for QuickJS: relative and project-root specifiers resolve against the project frame only. */
void nodellm_js_install_modules(JSRuntime *runtime, const NodeModules *modules);
/* True when a top-level line starts with an import or export statement (comments and strings are not parsed). */
bool nodellm_js_is_module_source(const std::string &source);
/* Evaluates the entry file (named by the frame) as a module; the caller checks JS_IsException. */
JSValue nodellm_js_evaluate_entry(JSContext *context, const std::string &source, const NodeModules *modules);

#pragma once
#include <string>
#include "sandbox-modules.h"

/* Runs JavaScript in a fresh QuickJS runtime. A project frame (modules non-null) runs the entry as an ES module that imports
 * project files only; without it the source runs as a plain script. Returns "OK\n" or "ERROR\n" plus stdout. */
std::string nodellm_js_run(const std::string &source, const NodeModules *modules);

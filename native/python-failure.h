#pragma once
#include <stddef.h>
#include "py/obj.h"
/* The entry file of a run and the script text the VM executes; failure sites are read from these. */
typedef struct {
    const char *entryName;
    size_t entryLength;
    const char *script;
    size_t scriptLength;
} NodeFailureSources;
void nodellm_python_failure_sources(const NodeFailureSources *sources);
/* The Python callable describe(error): (file, line, source text) of the innermost frame of the entry file, or None. */
mp_obj_t nodellm_python_failure_describer(void);

#pragma once
#include <stddef.h>
// Caller provides UTF-8 source, the project frame of a path run (empty for plain code; see sandbox-modules.h) and a bounded
// output buffer; no host resources are exposed. Returns -1 for invalid arguments or a malformed frame.
int nodellm_python_run(const char *source,size_t length,const char *frame,size_t frameLength,char *output,size_t capacity,size_t *written);

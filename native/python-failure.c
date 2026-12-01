#include <string.h>
#include "py/obj.h"
#include "py/runtime.h"
#include "python-failure.h"

/* Location of a failed test: the traceback is kept on the exception (innermost frame first, three values per frame). */

static NodeFailureSources sources; /* set for each test run; the VM is single-use per execution */

void nodellm_python_failure_sources(const NodeFailureSources *value) { sources = *value; }

/* Text of the 1-based [number] line of [text]: a pointer and its length; length 0 when the line does not exist. */
static void line_text(const char *text, size_t length, size_t number, const char **start, size_t *size) {
    size_t at = 0, current = 1;
    while (current < number && at < length) {
        if (text[at++] == '\n') current++;
    }
    size_t end = at;
    while (end < length && text[end] != '\n') end++;
    *start = text + at;
    *size = current == number ? end - at : 0;
}

static mp_obj_t failure_site(mp_obj_t error) {
    size_t count = 0, *items = NULL;
    if (!mp_obj_is_exception_instance(error)) return mp_const_none;
    mp_obj_exception_get_traceback(error, &count, &items);
    qstr entry = qstr_from_strn(sources.entryName, sources.entryLength);
    for (size_t at = 0; items && at + 3 <= count; at += 3) {
        if ((qstr)items[at] != entry) continue;
        const char *text = NULL;
        size_t length = 0;
        line_text(sources.script, sources.scriptLength, items[at + 1], &text, &length);
        mp_obj_t parts[3] = {
            mp_obj_new_str(sources.entryName, sources.entryLength),
            mp_obj_new_int((mp_int_t)items[at + 1]),
            mp_obj_new_str(text, length),
        };
        return mp_obj_new_tuple(3, parts);
    }
    return mp_const_none;
}
static MP_DEFINE_CONST_FUN_OBJ_1(failure_site_obj, failure_site);

mp_obj_t nodellm_python_failure_describer(void) { return MP_OBJ_FROM_PTR(&failure_site_obj); }

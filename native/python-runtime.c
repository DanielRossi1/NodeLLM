#include "python-runtime.h"
#include <setjmp.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "py/builtin.h"
#include "py/compile.h"
#include "py/gc.h"
#include "py/runtime.h"
#include "py/stackctrl.h"
#include "shared/runtime/gchelper.h"
#include "python-modules.h"
#include "python-test-mode.h"
#include "python-failure.h"

typedef struct {
    char *output;
    size_t size,capacity,limit;
    long long deadline;
    jmp_buf escape;
    int active,failed;
} Execution;
static Execution state; // SandboxService serialises VM executions in its isolated process.
static long long milliseconds(void) {
    struct timespec time;
    clock_gettime(CLOCK_MONOTONIC,&time);
    return (long long)time.tv_sec*1000+time.tv_nsec/1000000;
}
static void __attribute__((noreturn)) abort_execution(const char *reason) {
    state.failed=1;
    size_t length=strlen(reason);
    if (length<=state.capacity-state.size) { memcpy(state.output+state.size,reason,length);state.size+=length; }
    longjmp(state.escape,1); // Timeout/output limits cannot be caught by Python code.
}
void nodellm_python_check(void) {
    if (state.active && milliseconds()>=state.deadline) abort_execution("Tempo massimo Python superato");
}
void mp_hal_stdout_tx_strn_cooked(const char *text,size_t length) {
    if (!state.active) return;
    if (length>state.limit-state.size) abort_execution("Output Python oltre il limite");
    memcpy(state.output+state.size,text,length);state.size+=length;
}
void gc_collect(void) { gc_collect_start();nodellm_python_modules_mark();gc_helper_collect_regs_and_stack();gc_collect_end(); }
void nlr_jump_fail(void *value) { (void)value;abort_execution("Errore interno Python"); }
// MICROPY_PY_IO is enabled only for in-memory io.StringIO/BytesIO (json needs them); io.open is denied.
mp_obj_t mp_builtin_open(size_t n_args,const mp_obj_t *args,mp_map_t *kwargs) { (void)n_args;(void)args;(void)kwargs;mp_raise_msg(&mp_type_OSError,MP_ERROR_TEXT("File access is not available in the sandbox")); }
MP_DEFINE_CONST_FUN_OBJ_KW(mp_builtin_open_obj,1,mp_builtin_open);
int nodellm_python_run(const char *source,size_t length,const char *frame,size_t frameLength,char *output,size_t capacity,size_t *written) {
    *written=0;
    NodeModules modules;
    if (!source || length==0 || length>32768 || memchr(source,0,length) || capacity<128) return -1;
    if (frameLength && (!frame || nodellm_modules_parse(frame,frameLength,&modules)!=0)) return -1;
    if (!frameLength) modules.count=0;
    void *heap=malloc(16*1024*1024);char *script=malloc(length+1);
    if (!heap || !script) { free(heap);free(script);return -1; }
    memcpy(script,source,length);script[length]=0;
    memset(&state,0,sizeof(state));state.output=output;state.capacity=capacity;state.limit=capacity>1024 ? capacity-1024 : capacity/2;
    state.deadline=milliseconds()+2000;int stack_top;
    if (setjmp(state.escape)==0) {
        state.active=1;mp_stack_set_top(&stack_top);mp_stack_set_limit(256*1024);
        gc_init(heap,(char *)heap+16*1024*1024);mp_init();nodellm_python_modules_begin(&modules);
        nlr_buf_t exception;
        if (nlr_push(&exception)==0) {
            // The entry file is named by its project path (tracebacks and test failures name it); plain code keeps <stdin>.
            qstr name=modules.count ? qstr_from_strn(modules.records[0].source,modules.records[0].sourceLength) : MP_QSTR__lt_stdin_gt_;
            mp_lexer_t *lexer=mp_lexer_new_from_str_len(name,script,length,0);
            mp_parse_tree_t tree=mp_parse(lexer,MP_PARSE_FILE_INPUT);
            NodeFailureSources sources={modules.count ? modules.records[0].source : "",modules.count ? modules.records[0].sourceLength : 0,script,length};
            nodellm_python_failure_sources(&sources);
            mp_obj_t function=mp_compile(&tree,name,false);nodellm_python_modules_entry(mp_globals_get());mp_call_function_0(function);
            int failures=nodellm_python_is_test_file(&modules) ? nodellm_python_run_tests(mp_globals_get()) : 0;
            nlr_pop();
            if (failures>0) state.failed=1;
        } else { state.failed=1;if (!mp_obj_exception_match((mp_obj_t)exception.ret_val,&mp_type_SystemExit)) mp_obj_print_exception(&mp_plat_print,(mp_obj_t)exception.ret_val); }
    }
    // A timeout or output abort longjmps past execute()'s jump-callback pop, so the callback list must be cleared here too.
    state.active=0;MP_STATE_THREAD(nlr_top)=NULL;MP_STATE_THREAD(nlr_jump_callback_top)=NULL;nodellm_python_modules_end();mp_deinit();
    *written=state.size;const int result=state.failed ? 1 : 0;
    free(script);free(heap);memset(&state,0,sizeof(state));return result;
}

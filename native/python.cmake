if(NOT MICROPYTHON_EMBED_DIR)
  message(FATAL_ERROR "Generate the pinned MicroPython embed source and set MICROPYTHON_EMBED_DIR")
endif()
file(GLOB NODE_PYTHON_CORE CONFIGURE_DEPENDS "${MICROPYTHON_EMBED_DIR}/py/*.c")
# Only the extmod files listed in python-config/extmod-modules.txt are packaged; re1.5 is #included by modre.c.
file(GLOB NODE_PYTHON_EXTMOD CONFIGURE_DEPENDS "${MICROPYTHON_EMBED_DIR}/extmod/*.c")
add_library(nodellm_python SHARED ${NODE_PYTHON_CORE} ${NODE_PYTHON_EXTMOD}
  "${MICROPYTHON_EMBED_DIR}/shared/runtime/gchelper_generic.c" python-runtime.c python-modules.c python-test-mode.c python-failure.c python-unittest.c python-jni.c)
target_include_directories(nodellm_python PRIVATE python-config "${MICROPYTHON_EMBED_DIR}")
target_compile_definitions(nodellm_python PRIVATE NDEBUG _POSIX_C_SOURCE=200809L)
set_target_properties(nodellm_python PROPERTIES C_STANDARD 99 C_EXTENSIONS ON)
target_link_libraries(nodellm_python PRIVATE m)
target_link_options(nodellm_python PRIVATE "-Wl,-z,max-page-size=16384")

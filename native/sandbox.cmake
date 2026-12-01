if(NOT QUICKJS_SOURCE_DIR)
  message(FATAL_ERROR "Fetch the pinned QuickJS release and set QUICKJS_SOURCE_DIR")
endif()
add_library(nodellm_sandbox SHARED sandbox.cpp js-sandbox.cpp js-modules.cpp
  ${QUICKJS_SOURCE_DIR}/quickjs.c ${QUICKJS_SOURCE_DIR}/dtoa.c
  ${QUICKJS_SOURCE_DIR}/libregexp.c ${QUICKJS_SOURCE_DIR}/libunicode.c ${QUICKJS_SOURCE_DIR}/cutils.c)
target_include_directories(nodellm_sandbox PRIVATE ${QUICKJS_SOURCE_DIR})
target_compile_definitions(nodellm_sandbox PRIVATE _GNU_SOURCE CONFIG_VERSION="2026-06-04")
target_link_libraries(nodellm_sandbox PRIVATE m)
target_link_options(nodellm_sandbox PRIVATE "-Wl,-z,max-page-size=16384")

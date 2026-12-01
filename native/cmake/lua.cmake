# Lua 5.4 runtime: vendored core (third_party/lua, unmodified) plus the sandbox glue.
# Include from native/CMakeLists.txt; defines nodellm_lua (static) and, when
# NODELLM_LUA_HOST_TEST is ON, the host executable nodellm_lua_host_test.
set(NODELLM_NATIVE_DIR "${CMAKE_CURRENT_LIST_DIR}/..")
set(NODELLM_LUA_CORE_SOURCES
  lapi.c lauxlib.c lbaselib.c lcode.c lcorolib.c lctype.c ldblib.c ldebug.c ldo.c ldump.c
  lfunc.c lgc.c linit.c liolib.c llex.c lmathlib.c lmem.c loadlib.c lobject.c lopcodes.c
  loslib.c lparser.c lstate.c lstring.c lstrlib.c ltable.c ltablib.c ltm.c lundump.c
  lutf8lib.c lvm.c lzio.c)
list(TRANSFORM NODELLM_LUA_CORE_SOURCES PREPEND "${NODELLM_NATIVE_DIR}/third_party/lua/")

add_library(nodellm_lua STATIC ${NODELLM_LUA_CORE_SOURCES}
  "${NODELLM_NATIVE_DIR}/lua-runtime.c" "${NODELLM_NATIVE_DIR}/lua-io.c" "${NODELLM_NATIVE_DIR}/lua-libs.c" "${NODELLM_NATIVE_DIR}/lua-modules.c")
target_include_directories(nodellm_lua PRIVATE "${NODELLM_NATIVE_DIR}")
target_compile_options(nodellm_lua PRIVATE -Wall -Wextra -Werror)
set_source_files_properties(${NODELLM_LUA_CORE_SOURCES} PROPERTIES COMPILE_OPTIONS "-w")
set_target_properties(nodellm_lua PROPERTIES C_STANDARD 99 C_EXTENSIONS ON POSITION_INDEPENDENT_CODE ON)
target_link_libraries(nodellm_lua PRIVATE m)

option(NODELLM_LUA_HOST_TEST "Build the Lua sandbox host test" OFF)
if(NODELLM_LUA_HOST_TEST)
  add_executable(nodellm_lua_host_test "${NODELLM_NATIVE_DIR}/lua-host-test.c")
  target_include_directories(nodellm_lua_host_test PRIVATE "${NODELLM_NATIVE_DIR}")
  target_compile_options(nodellm_lua_host_test PRIVATE -Wall -Wextra -Werror)
  target_link_libraries(nodellm_lua_host_test PRIVATE nodellm_lua)
endif()

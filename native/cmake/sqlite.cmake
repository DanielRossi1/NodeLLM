# SQLite in-memory runtime (vendored amalgamation, public domain; see native/third_party/sqlite/SOURCE.md).
# Creates the static library nodellm_sqlite. The including CMakeLists owns the Android target wiring.
if(NOT TARGET nodellm_sqlite)
  set(NODE_SQLITE_NATIVE_DIR "${CMAKE_CURRENT_LIST_DIR}/..")
  set(NODE_SQLITE_SOURCE_DIR "${NODE_SQLITE_NATIVE_DIR}/third_party/sqlite")
  add_library(nodellm_sqlite STATIC
    "${NODE_SQLITE_SOURCE_DIR}/sqlite3.c"
    "${NODE_SQLITE_NATIVE_DIR}/sqlite-runtime.c"
    "${NODE_SQLITE_NATIVE_DIR}/sqlite-guard.c"
    "${NODE_SQLITE_NATIVE_DIR}/sqlite-print.c")
  target_include_directories(nodellm_sqlite PUBLIC "${NODE_SQLITE_SOURCE_DIR}" "${NODE_SQLITE_NATIVE_DIR}")
  target_compile_definitions(nodellm_sqlite PRIVATE
    SQLITE_OMIT_LOAD_EXTENSION SQLITE_DEFAULT_MEMSTATUS=1 SQLITE_THREADSAFE=0
    SQLITE_OMIT_DEPRECATED SQLITE_OMIT_SHARED_CACHE _POSIX_C_SOURCE=200809L)
  set_target_properties(nodellm_sqlite PROPERTIES C_STANDARD 99 C_EXTENSIONS ON POSITION_INDEPENDENT_CODE ON)
endif()

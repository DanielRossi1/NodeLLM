# SQLite (vendored amalgamation)

- Product: SQLite 3.54.1 (`SQLITE_VERSION` in `sqlite3.h`), amalgamation release.
- URL: https://www.sqlite.org/2026/sqlite-amalgamation-3540100.zip (listed on https://www.sqlite.org/download.html).
- Archive size: 2,990,966 bytes.
- Archive SHA3-256: `92281c86e2957f9b9305890f9ac04204caa7b677cc868dc326d942689df28e30` (matches the download page).
- Archive SHA-256: `0a9c8e34352dad46006aa82836d5383bff9dc6bc9ce5a60553c05aa30e6ad1f9`.
- Vendored files (SHA-256):
  - `sqlite3.c` `0c657666d819f261cc4007526ad57e1669de9949df7a8ea847aa284a2bf0ee52`
  - `sqlite3.h` `d6c84557261893439b341d2e6c35187ae3ea24fbfd843ad94616f72d89242b8c`
- License: public domain, per the SQLite copyright statement (https://www.sqlite.org/copyright.html).
- Local changes: none. Files are copied unmodified from the archive.
- Build flags are set by `native/cmake/sqlite.cmake` and must match the host command below:
  `SQLITE_OMIT_LOAD_EXTENSION SQLITE_DEFAULT_MEMSTATUS=1 SQLITE_THREADSAFE=0 SQLITE_OMIT_DEPRECATED SQLITE_OMIT_SHARED_CACHE _POSIX_C_SOURCE=200809L`.
- Host check (build dir outside sources):
  `gcc -std=gnu99 -O2 -Wall -Wextra -Werror <flags> -I native/third_party/sqlite -I native` then compile
  `native/sqlite-runtime.c native/sqlite-guard.c native/sqlite-print.c native/sqlite-host-*.c` and link with `sqlite3.c`.

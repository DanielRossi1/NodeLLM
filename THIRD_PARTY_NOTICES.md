# Third-party notices

NodeLLM includes or links the components below. License texts are in the repository paths shown.
Versions and checksums of fetched sources are pinned in `tools/ci/pins.env`.

| Component | Version / commit | License | License text |
| --- | --- | --- | --- |
| llama.cpp and ggml (native inference, fetched at build time) | commit `8bb3cf0d216a5ae48360179f2931daf284be4d01` | MIT | `web/licenses/llama.cpp.txt` |
| QuickJS (sandboxed JavaScript runtime, fetched at build time) | 2026-06-04 | MIT | `web/licenses/quickjs.txt` |
| MicroPython (embedded Python runtime; fetched for host checks, not yet enabled in the APK) | tag `v1.29.0`, commit `0fd6c573ea815774668bbb16b8e197c8822368b2` | MIT | `web/licenses/micropython.txt` |
| Lua (sandboxed Lua runtime, vendored) | 5.4.9 | MIT | `native/third_party/lua/LICENSE` |
| SQLite (vendored amalgamation) | 3.54.1 | Public domain | `native/third_party/sqlite/LICENSE.md` |
| nlohmann/json (vendored by llama.cpp, used by the native build) | 3.12.0 | MIT | `web/licenses/nlohmann-json.txt` |
| LLVM libc++ / libc++abi (Android NDK runtime) | NDK 30.0.16248370 | Apache-2.0 with LLVM exceptions | `web/licenses/libc++.txt` |
| Khronos OpenCL headers v2025.07.22 (compile-time declarations for the optional GPU backend; the ICD loader is built as a link stub and not packaged, the phone's own `libOpenCL.so` is used) | v2025.07.22 | Apache-2.0 | `web/licenses/opencl-headers.txt` |
| NanoHTTPD (HTTPS server) | 2.3.1 | BSD-3-Clause | `web/licenses/nanohttpd.txt` |
| Gson | 2.10.1 | Apache-2.0 | `web/licenses/gson.txt` |
| Bouncy Castle (bcpkix, bcprov, bcutil) | 1.86 | MIT | `web/licenses/bouncycastle.txt` |
| PdfBox Android (tom-roush) | 2.0.27.0 | Apache-2.0 | `web/licenses/pdfbox.txt`, notices in `web/licenses/pdfbox-NOTICE.txt` |
| Kotlin standard library | 2.0.21 | Apache-2.0; some files Boost-1.0 | `web/licenses/kotlin.txt`, `web/licenses/kotlin-boost.txt`, `web/licenses/kotlin-copyright.txt` |
| JetBrains annotations (Gradle dependency of Kotlin) | 13.0 | Apache-2.0 (as declared in its POM) | Apache-2.0 text: `web/licenses/kotlin.txt`; no separate copy in the repository |
| KaTeX (LaTeX rendering, bundled in `web/vendor/katex`) | 0.19.0 | MIT | `web/licenses/katex.txt` |
| KaTeX fonts (bundled) | from KaTeX 0.19.0 | SIL OFL 1.1 (see notices) | `web/licenses/katex-fonts.txt` |
| Bricolage Grotesque (bundled font, `web/fonts/bricolage.ttf`) | version not recorded in the repository | SIL OFL 1.1 | `web/fonts/bricolage-OFL.txt` |

Build-time tools that are not distributed in the APK, such as the Android SDK, Gradle, the Temurin JDK
and Node.js, keep their own licenses and are not listed here.

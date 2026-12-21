# Third-party notices

NodeLLM includes or links the components below. License texts are in the repository paths shown.
Versions and checksums of fetched sources are pinned in `tools/ci/pins.env`.

| Component | Version / commit | License | License text |
| --- | --- | --- | --- |
| llama.cpp and ggml (native inference, fetched at build time) | commit `8bb3cf0d216a5ae48360179f2931daf284be4d01` | MIT | `web/licenses/llama.cpp.txt` |
| whisper.cpp and its vendored ggml (speech-to-text, fetched at build time; separate `libnodellm-stt`) | tag `v1.9.6`, commit `96ec4d9823e9d0211944172da35f9f29134af990` | MIT | `web/licenses/whisper.cpp.txt` |
| Silero VAD model for whisper.cpp (voice activity detection; fetched by `tools/fetch-stt-vad.py` into `build/android-assets/stt` and packaged in the APK as `assets/stt/ggml-silero-v6.2.0.bin`) | Hugging Face `ggml-org/whisper-vad` revision `9ffd54a1e1ee413ddf265af9913beaf518d1639b`, file `ggml-silero-v6.2.0.bin` | MIT | `web/licenses/silero-vad.txt` |
| sherpa-onnx C API (text-to-speech engine inside `libnodellm-speech`, fetched at build time; compiled with kaldi-native-fbank 1.23.3, kaldi_native_io 1.23.2, kaldi-decoder 0.6.5, kaldifst 1.9.2, kaldi-hmm-gmm 1.4.0, OpenFst k2-fsa fork 1.8.5-2026-11-21, simple-sentencepiece 0.7 (all Apache-2.0), kissfft febd4cae... (BSD-3-Clause), utf8proc 2.12.0 and nlohmann/json 3.12.0 (MIT), Eigen 5.0.1 headers (MPL-2.0)) | tag `v2.0.4`, commit `4d40f91e0ddedf4bc7937aee5a2ca5862785a745` | Apache-2.0 | `web/licenses/sherpa-onnx.txt` |
| ONNX Runtime (inference runtime of the voice engine; Android: third-party static NDK rebuild of the MIT source pinned by sherpa-onnx, host: official Microsoft build) | 1.28.2, SHA-256 pins in `tools/ci/pins.env` | MIT | `web/licenses/onnxruntime.txt`, `web/licenses/onnxruntime-notices.txt` |
| Supertonic 3 int8 voice model (NOT bundled: downloaded by the master from `csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11` at revision `cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4`, a repackaging of `Supertone/supertonic-3` at `3cadd1ee6394adea1bd021217a0e650ede09a323`) | 7 files, 145.3 MB, checksums in `core/.../TtsCatalog.kt` | BigScience OpenRAIL-M (weights; the mirror's own LICENSE file is the MIT sample-code license). Use restrictions travel with the model and are shown before the download; generated audio must be disclosed as machine generated | `web/licenses/supertonic-3.txt` |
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

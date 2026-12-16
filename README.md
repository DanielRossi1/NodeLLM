# NodeLLM

NodeLLM turns an Android phone (no root) into a local AI node. The phone runs GGUF models
on the CPU with llama.cpp and serves a local chat and HTTPS APIs to clients on the same LAN.
The app is the master: only it loads models and changes server settings. It does not train or
fine-tune models.

## Screenshots

<p>
  <img src="docs/images/chat-answer.png" alt="Chat with a streamed answer" width="200">
  <img src="docs/images/composer-tools.png" alt="Composer menu: thinking effort, approvals, skills and tools" width="200">
  <img src="docs/images/models-context-slider.png" alt="Models page with the context window slider and RAM plan" width="200">
  <img src="docs/images/status-resources.png" alt="Status page with battery and per-core CPU frequency" width="200">
</p>

Captured on a Samsung SM-A528B (CPU inference, Qwen3.5-2B Q4_K_M).

## Features

- Local chat on the phone with streaming answers, Markdown, copyable code and collapsible reasoning.
- Model library: import a GGUF file, or search and download GGUF files from Hugging Face inside the app
  (resumable, SHA-256 verified), with per-model presets and an estimated RAM check before download.
  The context window is set with a slider and planned against the RAM available on the phone; what does
  not fit is streamed from storage.
- HTTPS server on a stable port (default 8080) with a LAN web UI. Clients authenticate with API keys
  and never receive master privileges. In a browser, clients get the chat interface only; model and
  server administration stay in the app on the phone.
- Global priority queue: the master's requests always run first. Client priorities are set per key and endpoint.
- Chat-completions-style `/v1/chat/completions` (JSON and SSE with usage), `/v1/responses`, and the messages-style `/v1/messages`.
- Text attachments (TXT, DOCX, ODT, PDF text extraction) for chat turns.
- Image input for vision models with a verified projector: attach a picture or take a photo in chat.
- Image generation with a single-file SD 1.x/SDXL GGUF diffusion model loaded on the phone: the chat becomes
  a prompt form (size, steps, CFG, sampler, seed), generated pictures are kept in the chat history with
  Save/Share, and the same generation is exposed at `POST /v1/images/generations` in the standard images-endpoint shape.
  CPU by default; OpenCL is used only after an on-device same-seed check passes.
- Sandboxed code tools for JavaScript (QuickJS), Python (MicroPython), Lua and SQL (SQLite),
  with fixed time, memory and output limits and no file, network or process access.
- Text skills you can browse and edit in the app. Each chat selects which skills the model can use,
  under the policy set by the master.
- Optional Brave Search key for web search.

## Requirements

- Android 8.0 (API 26) or later, arm64-v8a. The app is CPU-only today.
- RAM: a model must fit in the phone's available memory together with its KV cache and runtime
  margin. The app estimates this before you download or load a model.
- No model is bundled and none is recommended by the app. You choose the GGUF file.

## Install from a GitHub Release

1. Open the Releases page of this repository and download `nodellm-<version>.apk` and its `.sha256` file.
2. Verify the checksum on your computer: `sha256sum -c nodellm-<version>.apk.sha256`.
3. On the phone, allow installation from this source and open the APK.

Release builds are signed with the project's release key. Updates require the same key.

## First run

1. Open NodeLLM. It is the master and has no separate unlock step.
2. Go to **Models**, search Hugging Face for a GGUF model, read its info, and download a file that the
   RAM check marks as fitting. Or import a GGUF file you already have.
3. Load the model from the library. Then chat from the **Chat** page.
4. Optional: open **Administration** to create API keys for other devices, set the port, priorities and tools.

## Build from a clean clone

Host tools to install first: `git`, Python 3, `bash`, `curl`, `unzip`, `sha256sum`, a C/C++ compiler and CMake
(for the native libraries). Node.js 22 on `PATH` is needed for `tools/check-web.sh`, unless `.tools/node` exists.
Nothing else is installed system-wide: the JDK, Android SDK pieces, NDK, Gradle and the pinned sources
are downloaded into `.tools/` and checked against the digests in `tools/ci/pins.env`.

```bash
git clone <repository-url> NodeLLM
cd NodeLLM
python3 tools/bootstrap.py             # pinned sources, JDK 21, Android SDK, NDK, Gradle (a large download, about 2 GB; add --dry-run to preview the plan)
bash tools/build-android.sh assembleDebug
```

`tools/bootstrap.py` runs `tools/ci/bootstrap.sh` itself, so no other bootstrap command is needed.
Existing pieces in `.tools/` are kept and not downloaded again. The first build also downloads Gradle
dependencies into `.gradle-home/`, so it needs network access.

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.
Toolchains, caches and build output stay inside the repository (`.tools/`, `.gradle-home/`, `build/`).

## Host checks

```bash
bash tools/check.sh            # full host suite: Kotlin, JavaScript, native, HTTP, MCP and templates
bash tools/check-web.sh        # web UI checks only
bash tools/build-android.sh assembleDebugAndroidTest lintDebug
```

Device tests (`tools/device-smoke.py`, `tools/lan-smoke.py`) need a phone connected over ADB and are
optional. `bash tools/run-host.sh` starts a development server on loopback without inference.

## Not included / limitations

- MCP: HTTP tools/resources/prompts only, as client and as a built-in stateless server over the same policy broker. No stdio, OAuth, sampling, elicitation or persistent SSE sessions.
- Knowledge base / RAG: no embeddings or semantic retrieval; attachments use lexical extraction and BM25 with light stemming only.
- Video input and video/audio generation: not implemented. Image generation covers single-file SD 1.x/SDXL GGUF models only. Deep research and image search are implemented.
- Video input.
- GPU or NPU acceleration. Inference runs on the CPU.
- Sandbox languages beyond JavaScript, Python, Lua and SQL.
- Tool calls in chat-completions format on `/v1/chat/completions`.
- Embeddings and raw `/v1/completions`.
- Small models, such as 2B-class models, are unreliable on multi-step tasks.
- Performance depends on the phone; long contexts are limited by available RAM.

## Security notes

API keys and the master UI are served over HTTPS with a self-signed certificate. Verify its fingerprint
before trusting a node. The Android app keeps sensitive settings on the device; LAN clients cannot reach
administration routes.

## Third-party components

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Documentation

- [Architecture](docs/architecture.md) and [permissions](docs/permissions.md)
- [API](docs/api.md)
- [Model library](docs/model-library.md)
- [Tools](docs/tools.md)
- [Build and CI](docs/build-ci.md)
- [Dependencies](docs/dependencies.md)
- [Verification and limits](docs/verification.md)

## License

Copyright (c) 2026 Daniel Rossi. All rights reserved except as granted by the license below.

NodeLLM is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md). It is free for
personal, research, educational and other noncommercial use. Commercial use requires a separate license from
the copyright holder; contact the maintainer through this repository. This is not an OSI-approved open-source
license. Third-party components keep their own licenses, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

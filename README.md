# NodeLLM

NodeLLM turns an Android phone (no root) into a local AI node. The phone runs GGUF models
with llama.cpp, on the CPU by default, and serves a local chat and HTTPS APIs to clients on the same LAN.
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
- Thread auto-tuner: when a model loads with automatic threads and has no valid result yet, the phone measures
  thread counts on the device. A run starts only when the CPU is at or below 48 °C, the sweep stops at 80 °C
  and never goes past the 85 °C hard cap, the CPU cools between runs, and the sweep stays within a time budget.
  The measured best is kept, shown on the Models page, and can be measured again by the master.
- HTTPS server on a stable port (default 8080) with a LAN web UI. Clients authenticate with API keys
  and never receive master privileges. In a browser, clients get the chat interface only; model and
  server administration stay in the app on the phone.
- Global priority queue: the master's requests always run first. Client priorities are set per key and endpoint.
- Chat-completions-style `/v1/chat/completions` (JSON and SSE with usage), `/v1/responses`, and the messages-style `/v1/messages`.
  `POST /mcp` serves the tools that the node policy allows as a stateless MCP server.
- Text attachments (TXT, DOCX, ODT, PDF text extraction) for chat turns.
- Image input for vision models with a verified projector: attach a picture or take a photo in chat.
- Image generation with a single-file SD 1.x/SDXL GGUF diffusion model loaded on the phone: the chat becomes
  a prompt form (size, steps, CFG, sampler, seed) in a collapsible settings panel, generated pictures are kept in
  the chat history with Save/Share, and the same generation is exposed at `POST /v1/images/generations` in the
  standard images-endpoint shape. The Models page filters the library by kind: All, Text or Image generation.
  CPU by default; OpenCL is used only after an on-device same-seed check passes.
- Sandboxed code tools for JavaScript (QuickJS), Python (MicroPython), Lua and SQL (SQLite),
  with fixed time, memory and output limits and no file, network or process access.
- Built-in tools: an in-app MCP server with `calc` (exact arithmetic, no `eval`), `utc_time`, `word_count` and
  `device_status`. The model reaches them through `mcp.tools` and `mcp.call`, and each call needs the node
  owner's approval.
- Optional read-only Android service tools, each with its own switch in Administration and off by default:
  `calendar_events` (the next 1 to 14 days), `contacts_search`, `location_last_known` (the last stored fix,
  rounded to about 1 km) and `network_status`. Turning a switch on asks Android for its permission (calendar,
  contacts, coarse location); network status needs no prompt. A switch that is off hides its tool from the model.
- External MCP servers (Streamable HTTP) added by the master. When enabled, the model is told their names and
  finds their tools with `mcp.tools`; calls go through `mcp.call` with the same approval.
- Each turn the model receives the node's date, time zone and UTC offset. It formats dates and times in the
  user's language with a 24-hour clock, and it uses the built-in tools instead of memory for the time,
  arithmetic and counts.
- On/off settings in the web UI (Administration, Profile, Models, skills and MCP) use toggle switches.
- Text skills you can browse and edit in the app. Each chat selects which skills the model can use,
  under the policy set by the master.
- Optional Brave Search key for web search.

## Requirements

- Android 8.0 (API 26) or later, arm64-v8a. Inference runs on the CPU by default. The master can select the GPU
  in Administration once an on-device self-test shows the same answers.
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
- NPU acceleration. The GPU (OpenCL) is selectable only after its on-device self-test passes.
- Sandbox languages beyond JavaScript, Python, Lua and SQL.
- Tool calls in chat-completions format on `/v1/chat/completions`.
- Embeddings and raw `/v1/completions`.
- Small models, such as 2B-class models, are unreliable on multi-step tasks.
- Performance depends on the phone; long contexts are limited by available RAM.

## Security notes

API keys and the master UI are served over HTTPS with a self-signed certificate. Verify its fingerprint
before trusting a node. The Android app keeps sensitive settings on the device; LAN clients cannot reach
administration routes. Android service tools read calendar, contacts, location or network status only while
their switch is on and Android has granted the permission.

## Third-party components

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Documentation

- [Architecture](docs/architecture.md) and [permissions](docs/permissions.md)
- [API](docs/api.md)
- [Model library](docs/model-library.md) and [automatic limits](docs/automatic-limits.md) (context, threads and tuner)
- [Inference device](docs/inference-device.md)
- [Tools](docs/tools.md) and [MCP setup](docs/mcp-setup.md)
- [Build and CI](docs/build-ci.md)
- [Dependencies](docs/dependencies.md)
- [Verification and limits](docs/verification.md)

## License

Copyright (c) 2026 Daniel Rossi. All rights reserved except as granted by the license below.

NodeLLM is source-available under the [PolyForm Noncommercial License 1.0.0](LICENSE.md). It is free for
personal, research, educational and other noncommercial use. Commercial use requires a separate license from
the copyright holder; contact the maintainer through this repository. This is not an OSI-approved open-source
license. Third-party components keep their own licenses, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

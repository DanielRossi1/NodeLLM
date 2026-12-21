# Plan: in-app neural text-to-speech (Italian first)

Status (18 Dec 2026): phases 1 and 2 are implemented and host-verified, see `docs/speech.md` ("Text-to-speech: in-app neural voice"); phase 3 is done for the phone hands-free and the LAN page (see "Node voice in the LAN page" in `docs/speech.md`); phase 4 and every phone measurement are open. The text below is the original design. Facts carry a source; every
number not measured by us on the phone is marked UNVERIFIED-ON-PHONE; assumptions are listed in "Assumptions". This document
builds on `docs/speech-onnx-spike.md` (host measurements and pins already in the repo) and `docs/speech.md` (pipeline and queue contract).

## Requirements (owner)

- The phone has no platform `TextToSpeech` engine, and the owner does not want any external engine, Google service or Play services.
  The voice must be 100 percent in-app and offline, from a model downloaded in the app from Hugging Face like whisper, categorized
  "Text to speech", Italian first, also usable on the PC (host). Quality target: natural Italian, low first-audio latency.
- Repo rules that bind the choice: speech jobs go through the global queue (TTS only after the LLM job completed); no root; no vendor or
  assistant names in code (model names are fine in catalog data); no global installs; the repo license is PolyForm Noncommercial 1.0.0
  (`LICENSE.md`), so copyleft code (GPL) must not be linked into the app.

## Recommendation

One engine path: **sherpa-onnx C API (already pinned and built in the repo) running Supertonic 3 int8**, behind a new `TextToSpeech`
port. It is the only candidate that (1) speaks Italian from plain text with no phonemizer, (2) has a measured host result in this repo,
(3) fits our licensing (no GPL), (4) reuses an Android arm64 library that is already built (24.8 MB stripped).
The port keeps the engine replaceable: Pocket TTS (llama.cpp, no new native library) is the prepared plan B if the phone numbers fail the
gates in "On-device validation". Piper and Kokoro are rejected for now because of the phonemizer problem below.

Honest caveats, up front: the voice quality of Supertonic in Italian has NOT been judged by anyone (the spike samples exist in
`build/speech-samples/supertonic3-it-{1,2,3}.wav` for the owner to listen to before more work is spent); speed on the phone is unknown;
the weights are OpenRAIL-M (use restrictions travel with the model); the upstream project is archived.

## Why the obvious Piper/Kokoro path is blocked (fact)

sherpa-onnx v2.0.0 removed espeak-ng. In the pinned v2.0.4 source the `espeak-ng-data` / `data_dir` fields are documented as ignored
(`sherpa-onnx/c-api/c-api.h`, `csrc/offline-tts-vits-model-config.cc`, `offline-tts-kokoro-model-config.cc`: "Ignored since v2.0.0:
espeak-ng is no longer used"); VITS/Piper and Kokoro now require the caller to supply phoneme code points
(`SherpaOnnxGenerationConfig.phoneme_codepoints`). The Italian Piper voices are `phoneme_type: espeak`, `espeak.voice: it` (read from
`it_IT-paola-medium.onnx.json`), i.e. trained on espeak-ng phonemes. espeak-ng is GPL-3.0-or-later; with the app under PolyForm
Noncommercial it cannot be linked or shipped (`espeak-ng-data` is GPL data as well). A first-party Italian grapheme-to-phoneme that
reproduces espeak's output (stress, open/closed e and o, s/z voicing, geminates, loanwords) is a project of its own, unverifiable without
the real engine as oracle, and would define the voice quality. Not chosen; listed as a fallback in "Alternatives".

## Candidate comparison

| | (a1) sherpa-onnx + Supertonic 3 (RECOMMENDED) | (a2) sherpa-onnx + Piper IT | (a3) sherpa-onnx + Kokoro IT | (b) llama.cpp Pocket TTS IT | (b2) llama.cpp Qwen3-TTS |
| --- | --- | --- | --- | --- | --- |
| Engine license | sherpa-onnx Apache-2.0; ONNX Runtime MIT (spike table) | same | same | llama.cpp MIT (already in repo) | same |
| Weights license | BigScience OpenRAIL-M (`Supertone/supertonic-3` card: `license: openrail`; LICENSE in the repo; sample code MIT) | Paola: dataset CC0 (model card); Serena: dataset CC-BY-4.0, synthetic (card); Riccardo: M-AILABS, card says "See URL" (unverified); repo tagged MIT | Kokoro-82M Apache-2.0 (card) | CC-BY-4.0 (`kyutai/pocket-tts-without-voice-cloning` card) | Apache-2.0 (`Qwen/Qwen3-TTS-12Hz-0.6B-Base` card) |
| Italian input path | plain text, `lang=it` (list in `offline-tts-supertonic-impl.cc`), no phonemizer | needs espeak phonemes: BLOCKED (GPL) | needs espeak phonemes: BLOCKED (GPL) | SentencePiece text, language is in the weights | text, `--tts-lang it` |
| Italian voices | 10 styles F1-F5, M1-M5 (`voice.bin` 517,168 B), language-agnostic | paola medium (22.05 kHz, 1 spk), serena medium/high, riccardo x_low (16 kHz) | `if_sara`, `im_nicola` (522,240 B each) | preset voice `giovanni` (Italian, Common Voice clip) and others as KV prefixes; or zero-shot from a reference clip | needs a reference clip |
| Download size | 145.3 MB (sum of 7 files, below) | paola 63.2 MB + json 6 KB; serena 63.5 MB; riccardo 28.1 MB | model 86 MB (q8f16) to 326 MB (fp32) + 0.5 MB voices | `languages/italian/model.safetensors` 219 MB (needs conversion, see below) | 0.6B talker + codec, GB range (UNVERIFIED size) |
| Native size added to APK | 0 beyond the shared `libnodellm-speech.so` 24.8 MB stripped (9.5 MB gzip) | same lib | same lib | about 0 (mtmd already linked; arch `pockettts` is compiled in the pinned tree) | about 0 |
| Measured speed (host only) | RTF 0.24-0.26, 8 steps, 4 threads, TTFA = whole first chunk 2.2-2.6 s, peak RSS 291-307 MB, load 0.5 s (spike, measured here, host x86) | not measured here. Upstream claims real-time on small CPUs (UNVERIFIED) | not measured here | Kyutai claims ~200 ms to first chunk and ~6x real time on a MacBook Air M4 CPU, 2 cores (README; UNVERIFIED for this phone and for llama.cpp's implementation) | not measured; 0.6B+ model, expected heavy (assumption) |
| Quality evidence | no listening test; vendor WER chart only | none by us | Kokoro VOICES.md grades Italian voices C with training data "MM minutes" (weak) | none by us; Italian bundle did not work in sherpa (spike) | none |
| Blockers | OpenRAIL-M terms; archived upstream; speed/quality unknown on phone | phonemizer + GPL | phonemizer + GPL; weak Italian voices | no ungated llama.cpp-format GGUF: the `cstr/pocket-tts-GGUF` files are CrispASR format (`general.architecture = pocket-tts`, vendored llama.cpp expects `pockettts`); the cloning source `kyutai/pocket-tts` is gated (401); `llama-tts` requires a speaker reference clip | size, latency, reference clip |

Other candidates checked and rejected: OuteTTS 1.0 0.6B (Apache-2.0, Italian) needs the DAC codec and the vendored `tools/tts` no longer
supports OuteTTS (README lists only Qwen3-TTS and Pocket TTS); Llama-OuteTTS-1.0-1B is CC-BY-NC-SA 4.0. Pocket TTS through sherpa-onnx:
the Italian bundle produces garbage in v2.0.4 (spike). The old WavTokenizer/OuteTTS 0.2 GGUF path is English/Chinese/Japanese era and not
Italian-capable (not re-verified, assumption).

## Supertonic 3 package: exact files and licenses

Source repo for the download: `csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11` @ `cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4`,
a sherpa-onnx re-packaging (int8) of `Supertone/supertonic-3` @ `3cadd1ee6394adea1bd021217a0e650ede09a323`. Files verified in
`build/speech-models/supertonic3/` and by the Hugging Face tree API (size; LFS sha256 first 16 hex):

| File | Bytes | sha256 (first 16) |
| --- | --- | --- |
| `duration_predictor.int8.onnx` | 3,700,147 | c3eb91414d5ff8a7 |
| `text_encoder.int8.onnx` | 36,416,150 | c7befd5ea8c31197 |
| `vector_estimator.int8.onnx` | 78,400,833 | 20cd86fa5c6effed |
| `vocoder.int8.onnx` | 25,991,073 | e923d60f53f95eb1 |
| `voice.bin` | 517,168 | 67d5209b0ee8ce6c |
| `unicode_indexer.bin` | 262,144 | 8402ca48e5189a89 |
| `tts.json` | 8,253 | (git blob, no LFS) |
| `LICENSE`, `README.md` | 1,070 / 19,518 | (git blobs) |

Total about 145.3 MB. License text: the original model license is `LICENSE` in `Supertone/supertonic-3` (OpenRAIL-M; its README states "The
accompanying model is released under the OpenRAIL-M License" and the sample code MIT). The mirror's own `LICENSE` file says MIT, which is the
sample-code license, not the weights license: the catalog must show OpenRAIL-M. The "no espeak-ng-data" row of the manifest is empty on
purpose: this model needs only `tts.json` and `unicode_indexer.bin` for text processing.

OpenRAIL-M obligations (from the spike, to be re-read in the LICENSE before shipping): use restrictions must be passed to anyone who
redistributes the model; generated content must be disclosed as machine generated in contexts where it is published. Consequence for the
node: show the restrictions at download time (master accepts), include the notice in `THIRD_PARTY_NOTICES.md` and the web license page,
and add the disclosure line to the response headers of `/v1/audio/speech` (`X-Synthetic-Audio: true`) and to the API docs.

## Architecture (fits the existing adapters)

```
HF listing (HubCatalog)  ->  ModelDownload (companions)  ->  library entry kind "tts"  ->  ActiveTtsModel (master selection record)
                                                                                                 |
 VoiceTurn: STT job -> LLM job -> `speak`  ->  SpeechService.submitSpeak(JobEngine native job, endpoint audio.speech)
                                                                                                 |
                                         TtsEngineHolder (lazy load in the job, idle unload, like SpeechEngineHolder)
                                                                                                 |
                              TextToSpeech port -> SherpaTextToSpeech (JNI/JNA-free shim over libnodellm-speech)
                                                                                                 |
                                      PcmSink port: AndroidPcmPlayer (AudioTrack)  |  host WAV/stdout  |  HTTP WAV response
```

- Port (gateway, platform-agnostic): `interface TextToSpeech { fun synthesize(text: String, voiceId: Int, speed: Float, language: String, sink: PcmSink): TtsResult; fun cancel(); fun close() }`
  with `PcmSink.accept(samples: FloatArray, sampleRate: Int): Boolean` (false cancels). One blocking call, final result is the stream end;
  cancel is the progress-callback return value, the same shape as `SpeechToText`.
- Queue: a TTS job is a `JobEngine.submitNative(identity, Endpoints.AUDIO_SPEECH, work)` (the endpoint and the native-job path already exist),
  submitted only after the LLM job completed, per the pipeline contract. The job streams PCM chunks to the sink while it runs; the whole
  synthesis is still one global-queue job (no sentence-by-sentence re-enqueue, so master priority and the "no overlap with generation"
  rule hold). Master priority and client priorities are the existing ones.
- Hands-free `speak`: `Speaker` (`HandsFreeSession`) gets a second implementation `NeuralSpeaker` (calls the TTS job and plays through
  `AndroidPcmPlayer`); `AndroidSpeaker` over the platform engine stays only as a detector-gated adapter that is used when the platform
  reports an installed offline engine, and is never advertised or recommended when it is absent. Missing voice model: the message is
  "No voice model is installed. Download one in Models > Text to speech." (no mention of external engines or services).
- Playback: `AudioTrack` in `MODE_STREAM`, `USAGE_VOICE_COMMUNICATION` / `CONTENT_TYPE_SPEECH` so the platform echo canceller used by hands-free has the
  correct reference; Supertonic is 44.1 kHz, which `AudioTrack` plays natively (no resampler needed); barge-in = `pause/flush/release` plus engine `cancel`.
- Catalog and library: a TTS voice is a multi-file package, so the library entry gets `kind = "tts"`, `ModelDescriptor.tts: TtsModelHeader`
  (family, languages, sample rate, speaker count, files) next to the existing `speech` block. Hugging Face listing adds a "Text to speech"
  filter in `web/model-kind.js`/`model-variants.js`; the catalog is data-driven by a bundled manifest of known packages (repo, revision, files with size and
  sha256, license id and text file, languages, family) because Hub metadata cannot identify a sherpa package. The existing resumable
  downloader (`ModelDownload.start(variant, companionFor)`) already downloads a companion beside a main file; extend it to a file list with
  per-file checksum and one atomic "package complete" marker (partial packages are never selectable).
- Master selection: `PUT /api/admin/models/tts` `{ "id": ... , "voice": 0..9, "speed": 0.8..1.3 }`, stored as `tts-model.json` through
  `RecordStore` (the `SpeechModelSelection` pattern). Users can read it; only the master sets it. The same engine and voice serve master and clients.
- RAM: `TtsMemory` as ESTIMATE (weights = package size; ORT arenas and activations from measurements, until then host peak RSS 307 MB
  as the labelled upper reference); shown in the verdict and Status like the speech model, replaced by measured values after phone runs.
  Residency: lazy load inside the job, idle unload (reuse `SpeechEngineHolder` logic through a small shared `IdleResidency` helper rather than a copy), pinned by a hands-free session.
- Host/PC: same `libnodellm-speech.so` built by `tools/build-speech-onnx.sh host` (official ORT shared library beside it, `$ORIGIN` rpath),
  `HostSpeech` gets `--tts-model` and `--tts-library`; output to the HTTP route and the web UI; local playback on the PC is done by the browser
  (Web Audio / `<audio>` from the WAV response), no host audio library is added.
- HTTP: `POST /v1/audio/speech` (`{"model","input","voice","response_format":"wav","speed"}`), WAV (or chunked PCM16 for streaming), `audio.speech`
  endpoint priority, same auth and quota rules as other endpoints; input limit (for example 4000 characters) and a clear 503 when no voice model is selected.
- Build inside the repo: no new global tool. `tools/ci/pins.env` already pins sherpa-onnx `v2.0.4` (commit, archive sha256) and the two ORT archives;
  `tools/build-speech-onnx.sh android|host` already builds into `build/speech-onnx/<target>`. Missing: wire it into `tools/build-native.sh` and the Gradle
  jniLibs copy, add a first-party C shim (`native/speech-onnx/tts-shim.c` + JNI) exposing only create/destroy/synthesize/cancel for the supported family, and a
  version-script/export test. The CPU must be checked at runtime exactly as `AndroidSpeechLibrary` does for dotprod.
- Naming: engine classes `SherpaTextToSpeech`/`NeuralSpeaker` are neutral (library names are technical, not assistant or vendor product claims
  in UI); user-facing text says "Voice model". Model names appear only in the catalog data.

## Phases, files, tests

Phase 0 (no code, 1 session): owner listens to `build/speech-samples/supertonic3-it-*.wav`. If the voice is unacceptable, stop and go to plan B before any work.

Phase 1, native + port on host (checkable without the phone):
- create `gateway/.../TextToSpeech.kt` (port, `PcmSink`, `TtsResult`, `TtsCancelled`), `SherpaTextToSpeech.kt`, `SherpaRuntime.kt` (JNI object, `NativeLibraryLoader` reuse),
  `TtsEngineHolder.kt`, `ActiveTtsModel.kt`, `native/speech-onnx/tts-shim.{h,c}` + `tts-jni.c`, `host/.../HostSpeech.kt` flags.
- modify `native/speech-onnx/CMakeLists.txt` (shim + JNI, export list in `speech-symbols.lds`), `tools/build-speech-onnx.sh`, `tools/build-native.sh`, `tools/kotlin-checks.txt`.
- tests (host, in the repo style): `TextToSpeechPortChecks` (fake engine: chunk order, cancel mid-stream returns promptly, final result once), `TtsQueueChecks` (TTS job waits for the LLM job, master lane first, cancel of queued and running job, no overlap with a generation),
  `TtsEngineHolderChecks` (lazy load, idle unload, pin, path change), `SupertonicSmokeChecks` (real engine on three Italian sentences when `libnodellm-speech.so` and the package exist, otherwise SKIP; asserts sample rate 44100, non-silent RMS, duration within 0.3 to 1.0 s per 10 characters, determinism not required), shim symbol export check.

Phase 2, library and catalog:
- create `core/.../TtsModelHeader.kt`, `TtsMemory.kt`, `TtsModelSelection.kt`, `TtsPackageManifest.kt`; modify `ModelDescriptor.kt` (optional `tts`, registry reader version bump with a legacy-loads check as for `speech`), `ModelFileNames.kt`,
  `ModelRegistry.kt`, `android/.../HubCatalog.kt` (manifest-driven listing, category "Text to speech"), `ModelDownload.kt` (file list + per-file sha256 + atomic package marker), `AndroidModelRepository.kt`, `web/model-kind.js`, `web/model-variants.js`, Models page strings, license text file `web/licenses/supertonic-3.txt`, `THIRD_PARTY_NOTICES.md`, `web/license-notices.js`.
- tests: manifest parse and checksum failure, partial package never listed active, resume after a kill between files, registry v12 descriptors still load, kind filter counts, license acceptance required before download.

Phase 3, voice turn and hands-free:
- modify `VoiceTurn.kt` (after the LLM job: enqueue the TTS job; `speak` event gains `audio: "node"` when a voice model is active), `SpeechService.kt` (`submitSpeak`), `VoiceRoutes.kt`, `HandsFreeSession.kt` wiring, `AndroidSpeaker`→`NeuralSpeaker` selection in `VoicePort.kt`, new `AndroidPcmPlayer.kt`, `web/speech-output.js` (node audio path for the master WebView through the port, WAV playback for LAN clients), `docs/api.md`.
- tests: `VoiceTurnChecks` (TTS enqueued only after LLM done; failure of TTS names stage `tts`, never starts later stages; cancel during TTS), `HandsFreeSessionChecks` (barge-in stops the player and cancels the job), route test for `/v1/audio/speech` (auth, 503 without model, WAV header, synthetic-audio header), web checks for the missing-model message.

Phase 4, quality and latency work after measurement: chunking by `SpokenText.sentences` with sherpa `max_len` set near 120 characters (the default is 300) so the first chunk is short; `num_steps` 5 (sherpa default) versus 8 (spike) chosen from listening and RTF; text normalizer for Italian numbers, dates, euro, abbreviations before synthesis (first-party, rule-based, tested; the model reads digits itself in an unverified way); thermal back-off with the existing thermal policy.

## On-device validation plan (all UNVERIFIED until run on the phone)

Use `adb` discovery only, no hard-coded serial; follow the phone rules (awake, USB). Test input: the three Italian sentences of the spike plus a 300-character paragraph and a sentence with numbers.
Record per run: device model and SoC read from the phone, Android version, library/ORT versions, thread count, `num_steps`, voice, battery temperature before/after, power mode.

| Metric | How | Gate to keep this path |
| --- | --- | --- |
| RTF (generation time / audio duration), median and P90 of 20 runs after 3 warm-ups | native timer around `synthesize`, logged | median RTF <= 0.7 at 5 steps, 4 threads |
| First-audio latency | time from `speak` event to the first `AudioTrack.write` | <= 2.0 s median for a sentence of <= 100 characters, after load |
| Cold load | time to create the engine | <= 3 s (host 0.5 s) |
| Peak RAM | `/proc/<pid>/status` VmHWM and PSS via `dumpsys meminfo` while synthesizing, with and without a chat model resident | <= 450 MB over baseline (host 307 MB); record the margin left with the chat model |
| Sustained use | 30 minutes of hands-free turns, thermal sensor | no thermal throttle below RTF 1.0; no OOM kill |
| Correctness | 10 Italian sentences checked by the owner (listening); decode the output WAV, assert no clipping, no 40 s runaway, correct duration | owner accepts naturalness |
| Interaction | barge-in, cancel, queue order with a running LLM job, screen off behaviour | matches `docs/speech.md` states |

If RTF or first-audio fail the gates: (1) reduce `num_steps` and `max_len`; (2) if still failing, run the plan B experiment below before changing the engine contract.

## Plan B (prepared, not started): Pocket TTS on the existing llama.cpp stack

Evidence: the pinned llama.cpp (`.tools/llama.cpp`, commit `8bb3cf0d`) contains `LLM_ARCH_POCKETTTS` (`src/models/pockettts.cpp`),
`tools/mtmd/models/pockettts-{gen,seanet,spkenc}.cpp`, the C API `mtmd_helper_gen_audio_*` and `tools/tts` (`llama-tts -m model.gguf -mm mmproj.gguf --tts-speaker-file ref.wav`).
`libmtmd` is already linked by `libnodellm.so`, so the APK grows by about zero, but our JNI would need a thin wrapper over `mtmd_helper_gen_audio_*` and the speaker encoder.
Open problems: no ungated GGUF in llama.cpp's own format was found, so the model would have to be converted from the Kyutai repository
(`languages/italian`), whose cloning variant is gated (accept terms with an account) and whose ungated `pocket-tts-without-voice-cloning` repo may not
include the speaker encoder needed for `--mmproj` (not verified); a redistribution host for converted files is needed; the voice needs a reference clip whose
rights are clean (candidates: Kyutai's Common Voice based `giovanni` clip, license to check in `kyutai/tts-voices`; a Paola (CC0) or synthetic Serena (CC-BY-4.0)
recording). Quality and speed in llama.cpp are unmeasured. Run it only as a time-boxed host experiment, after the Supertonic phone gate fails.

## Alternatives not chosen

- First-party Italian G2P plus Piper (Paola 63.2 MB CC0 dataset, Serena 63.5 MB CC-BY-4.0): small and probably fastest, but the G2P is a large risky project (see above). Revisit only if both Supertonic and Pocket fail.
- Qwen3-TTS (Apache-2.0, Italian in `--tts-lang`): the GGUF in the llama.cpp docs is 1.7B; too heavy for first-audio latency on a phone (assumption); possible later as a high-quality host-only voice.
- Platform voices: not available on the target and excluded by the owner.

## Assumptions (explicit)

1. The phone's CPU is slower than the 12-thread x86 host by a factor of about 2 to 4 per thread; RTF 0.24 at 8 steps could become 0.5 to 1.0 there. This is the main risk and the reason for the gates.
2. Lowering `num_steps` from 8 to 5 reduces time roughly proportionally (vector-estimator dominated); not measured.
3. Supertonic's voice quality in Italian is acceptable; no one has listened to the samples.
4. The static third-party ORT Android build (pins in `docs/speech-onnx-spike.md`) runs on the phone's CPU; the library has never been executed on a phone.
5. OpenRAIL-M is acceptable for the owner for personal use of a noncommercial app; this is a product/legal decision to confirm, not a technical fact. Not legal advice.
6. Piper "riccardo" dataset license (M-AILABS) was not verified.

## Sources

- sherpa-onnx v2.0.4 source in `.tools/sherpa-onnx` (pinned in `tools/ci/pins.env`); host measurements in `docs/speech-onnx-spike.md`.
- https://huggingface.co/rhasspy/piper-voices (it/it_IT: paola/medium, riccardo/x_low, serena/medium; MODEL_CARD files; repo license tag mit)
- https://huggingface.co/hexgrad/Kokoro-82M (Apache-2.0; `VOICES.md` Italian grades C), https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX (file sizes)
- https://huggingface.co/Supertone/supertonic-3 (OpenRAIL-M, languages incl. `it`), https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11 (file sizes, hashes)
- https://huggingface.co/kyutai/pocket-tts-without-voice-cloning (CC-BY-4.0, speed claims, voices list), https://huggingface.co/kyutai/tts-voices (voice licenses), https://huggingface.co/cstr/pocket-tts-GGUF (CrispASR format)
- https://huggingface.co/OuteAI/OuteTTS-1.0-0.6B, https://huggingface.co/OuteAI/Llama-OuteTTS-1.0-1B, https://huggingface.co/Qwen/Qwen3-TTS-12Hz-0.6B-Base (license tags)
- `.tools/llama.cpp/tools/tts/README.md`, `src/llama-arch.cpp` (pinned llama.cpp)

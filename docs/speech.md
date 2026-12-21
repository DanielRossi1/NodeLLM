# Speech: STT, TTS and hands-free

Status: phase 1 (native speech-to-text engine), phase 2 (platform voices) and the phase 3 queue/HTTP/voice-turn work are implemented and
host-verified; the model library kind `stt` is done; phase 4 phone side (hands-free) is compiled and host-checked. Nothing here is verified on a phone yet.

## Goal

Secondary speech models make a session with the main model more interactive: speech-to-text (STT) turns the
user's voice into a prompt, text-to-speech (TTS) reads the answer, and a hands-free mode lets the owner use the
node only by talking. It must work in the Android app and on the desktop host. These models are helpers, not
chat models: they never hold the chat slot, never get tools, and never grant themselves permissions.

## Phases

| Phase | Content | State |
| --- | --- | --- |
| 1 | Native STT engine (whisper.cpp), `SpeechToText` adapter, host smoke check | done, host only |
| 2 | Platform TTS read-aloud (Android `TextToSpeech`, host `espeak-ng` when present) | planned |
| 3 | `/v1/audio/transcriptions`, model library kind `stt` (done, see below), RAM accounting, queue integration | in progress |
| 4 | Hands-free loop: VAD, utterance segmentation, barge-in, echo cancellation | phone side implemented (compiled, host-checked, not on a phone); web side by the web UI work |
| 5 | Optional neural TTS | pending owner decision |
| later | Screen-off hands-free through a microphone foreground service | planned |

## Phase 1: what exists

- Source: whisper.cpp v1.9.6 (MIT), pinned in `tools/ci/pins.env` (commit and archive SHA-256), fetched by
  `tools/ci/bootstrap.sh` into `.tools/whisper.cpp`. License: `web/licenses/whisper.cpp.txt`, listed in
  `THIRD_PARTY_NOTICES.md`.
- Native: `native/stt/` is a standalone CMake project. whisper.cpp is built static with its own vendored ggml and
  wrapped in one shared library, `libnodellm-stt`, with `-Bsymbolic` and `--exclude-libs,ALL` so only the JNI
  entry points and the narrow C API (`native/stt/stt.h`) are exported; it cannot interpose libnodellm's ggml.
  Build with `tools/build-stt.sh host|android` (the Android build also runs from `tools/build-native.sh`).
  CPU only: no GPU or NPU is claimed. The Android build targets ARMv8.2 dotprod+fp16 like the image engine, and
  `WhisperRuntime` refuses to load on an ARM CPU without dotprod.
- C API: load(model path, threads), transcribe(float PCM 16 kHz mono, language or auto, translate, threads) ->
  text, detected language, audio duration, processing time; cancel; free. One transcription at a time per handle.
- Kotlin (`gateway`, shared by Android and host): `SpeechToText` interface, `Transcription`, `SpeechCancelled`,
  `Pcm` (int16 to float, linear resample to 16 kHz), `SpeechThreads.cap`, `WhisperRuntime` (JNI),
  `NativeLibraryLoader` and `WhisperSpeechToText`. The same JNI class serves both targets; library loading is a
  platform adapter installed with `WhisperRuntime.install`: the host check calls `System.load(<abs path>)`; the
  Android adapter (dotprod check, then `System.loadLibrary("nodellm-stt")`) is wired in phase 3.
- whisper.cpp's Silero VAD is wired since 17 Dec 2026 as a second-stage filter inside `whisper_full` (see "Quality levers" below);
  the energy segmenter of phase 4 still cuts the utterances.
- Models are GGML `.bin` files from the official Hugging Face repo `ggerganov/whisper.cpp` (MIT).

## Model library kind `stt` and the active speech model (17 Dec 2026)

Speech-to-text models are a library kind, `stt`, next to text and image models. Status: host verified; not verified on the phone.

- Files: whisper.cpp ggml `.bin` from the official repository `ggerganov/whisper.cpp` (names `ggml-*.bin`). The Hugging Face
  listing reads their size and LFS SHA-256 at the pinned commit, like GGUF files; a file without a published checksum is not selectable.
  The download, the resumable Range transfer, the verification and the physical deletion are the same code as for GGUF (`ModelFileNames`
  chooses the extension; `ModelDescriptor.describe` chooses the reader).
- Kind and languages come from the ggml header (`SpeechModelHeader`, pinned whisper.cpp v1.9.6): magic `ggml`, eleven int32 hyperparameters.
  A vocabulary of 51865 or more tokens is multilingual; 51864 is English only (shown as "English only"). The name's `.en` only
  pre-labels the listing (the `.en` infix before the quantization suffix, e.g. `ggml-small.en-q8_0.bin`).
  The page reads `descriptor.speech.multilingual`: `SpeechModelHeader` serializes it (and `quantization`) through a Gson adapter, because Gson drops
  computed properties. Stored v12 descriptors keep only the header fields and decode unchanged, so no migration or re-download is needed.
- RAM: `SpeechMemory` is an ESTIMATE (weights = file size, decoder self and cross caches in F16, encoder attention scores, activations,
  runtime margin). It is checked against the whisper.cpp README memory table within 10 percent. It is labelled as an estimate in the verdict,
  in the pre-download verdict and in the library's `speech` block (`basis: ESTIMATE`, `measured: false`).
  The speech model runs beside the chat model: the verdict compares the estimate with free RAM now, with no credit for the chat model.
- Selection: the master selects one active speech model in Models (`PUT /api/admin/models/speech` with `{"id": "<library id>"}`, or
  `{"id": null}` to clear). It is stored as the record `speech-model.json` through the `RecordStore` port (`SpeechModelSelection`; `fileRecordStore` adapts the model folder; atomic write). Selecting loads nothing.
  Loading an `stt` model in the chat engine is refused.

Handoff to phase 3: the speech chain reads the model only through the gateway interface

```kotlin
interface ActiveSpeechModel { fun current(): ActiveSpeechModelRef? }
data class ActiveSpeechModelRef(val id: String, val path: String, val displayName: String, val multilingual: Boolean)
```

`LibraryActiveSpeechModel(library, selection)` is the implementation over the model library; `AndroidModelRepository.activeSpeech()` returns it.
`current()` is null when nothing is selected, the record is gone, or the file is missing. Phase 3 passes `path` (absolute, installed weights) to `WhisperRuntime`/`SpeechToText`
and requests a language only when `multilingual` is true. The phase-3 agent owns the wiring: the temporary explicit master setting for the STT model
path is replaced by this provider and is removed in phase 3, not by the model library work.

Not yet: the Status page RAM breakdown does not list the speech model (the library reports it); speech model import from a file picker
(only the Hugging Face download adds `.bin` files); search results for speech repositories come from an unfiltered Hub search keeping
names that contain "whisper", and each variant is still checked by its listing.

## Pipeline contract (phases 3 and 4)

The voice pipeline is strictly sequential and deterministic, identical for master and clients:

1. Recording and everything before STT (capture, VAD, utterance segmentation, resampling) runs locally on the
   capturing side (the phone's own audio stack for the master, the browser for a client). It is not queued.
2. STT is enqueued as one job carrying the final, immutable PCM of the utterance.
3. The LLM job that processes the transcript is enqueued only after the STT job completed successfully: never in
   parallel, never speculatively, never on a partial transcript (STT returns one final `Transcription`).
4. TTS (changed on 18 Dec 2026 by an explicit owner instruction, see "Speaking while the model writes"): the speech of each
   completed sentence of the answer is enqueued while the model still generates; it never waits for the end of the LLM job. The
   17 Dec rule "TTS only after the LLM completed, no sentence-streaming TTS" no longer applies.

Each stage consumes the previous stage's final output. A failure or cancel at any stage stops the chain with an
explicit status naming the stage (`stt`, `llm`, `tts`) and the reason; later stages are never enqueued. The order is
the same for the master and for clients; the master only has absolute priority at each enqueue.

`SpeechToText.transcribe` is shaped for this: a pure blocking function (immutable PCM in, one final result out),
cancellable, with no streaming callbacks and no knowledge of users or queues. A chain driver (phase 3) owns the
sequencing: it submits the STT job, waits for its terminal state, then submits the LLM job with the transcript as
the user turn, waits, then submits TTS with the final answer text. A cancel from the user cancels the current job and
marks the chain stopped.

## Speaking while the model writes (18 Dec 2026)

Owner instruction: "playback must start even while the model is still generating, if possible, taking whole sentences up to the period". Status: host
verified (Kotlin and node checks, fakes and the real queue); NOT verified on a phone.

- **Sentence source.** `ConversationEngine.visibleSoFar` returns the visible prose of the model turn a live run is generating, with the name of that turn (its job):
  after the reasoning block, cut before any tool-call markup, protocol tags removed (`InterruptedTurn.visible`). A reasoning block that the chat template pre-opened
  (`reasoningPrefilled`) and that has no closing marker yet counts as reasoning only: nothing is visible, so reasoning is never read. Between two turns the text is empty.
  Once the run corrects or re-prompts the model (`ConversationRun.correcting()`: format or final-answer correction, plan re-prompt, reasoning resume) the text is withheld:
  such a turn is a draft the final answer may replace. `VoiceAnswerState.visible` and `.turn` carry it; `VoiceTurn` keeps one `SpokenSentenceStream` per model turn (a
  tool step starts a new turn whose text is unrelated to the previous one) and announces every completed sentence as a `sentence` event (`docs/api.md`). An empty or shorter
  snapshot is ignored by the cutter (it is not a rewrite). When the run completes, `VoiceTurn.remainder` cuts the final answer with the same rules and compares it with what was
  announced: if the final text extends the sentences of the last turn (or of all turns, for a continued run) the rest follows as `sentence` events; if it differs (a draft that was
  read was replaced) the sentences not announced yet follow, and a sentence that was already read is never sent again. The final `speak` event has `streamed: true` whenever any
  sentence was announced, and `streamed: true` is final: its `text` is the whole answer for display and clients never read it again. An answer that arrives whole is not announced
  sentence by sentence (`speak` carries it with `streamed: false`, as before).
- **Sentence rules** (`SpokenSentenceStream`, Kotlin; `web/speech-sentences.js`, the same rules for the live LAN hands-free): a sentence ends at `. ! ? …`
  (closing quotes and brackets included) followed by whitespace, at a blank line, and at the end of a list item, heading or table row. Never inside numbers (`3.14`, `1.000`),
  after an abbreviation that is never an ordinary word (`ecc.`, `es.`, `Sig.`, `Dr.`, `e.g.`, `p.m.`), an initial or a single letter, after one that is also a word or a month only when a number
  follows (`art. 5`, `No. 3`, `dic. 2026`; `Turn it on.` and `I set.` end the sentence; the lists `ABBREVIATIONS` and `NUMBERED_ABBREVIATIONS` are the same in Kotlin and `speech-text.js`, and
  `tools/speech-sentence-fixtures.json` is cut by both in the checks), a list number (`1.`), inside a code block (an unclosed block waits; a closed one
  is dropped or becomes the language's "code omitted" sentence) or inside a URL or file name. A sentence under 20 characters waits and is spoken with the next one. A run of
  more than 200 characters without a stop is cut at the first comma, semicolon or colon (300 characters without any punctuation: at a space). The rest is flushed when the
  run completes. A snapshot at least as long as the cut text that no longer starts with it (the model rewrote it) is not cut further and never repeated; an unterminated final
  code fence is closed by the end of the answer (same in Kotlin and JS).
- **One chunk policy for every synthesis path** (`SpeechChunks`, mirrored by `planChunks` in `speech-sentences.js`): whole sentences; very short ones merged; only a sentence longer than
  200 characters is split, at a clause end; a first sentence longer than 150 characters is split at the first clause end after 60 characters (first audio comes from sentence one,
  never from the middle of a phrase). It replaces the old 40/70/110-character plan. Used by `NeuralSpeaker` (hands-free, read-aloud through `PageSpeech`) and the page
  (`speech-reader.js`, `handsfree.js`); the engine's own chunk size is its default (300), so it only cuts a sentence longer than that.
- **Audio lane.** TTS and the LLM shared the single inference worker, so a synthesis could not run during a generation. `Endpoints.AUDIO_SPEECH` jobs now run in `Lane.AUDIO`:
  the same scheduler and queue limits, the master first inside the lane, endpoint and key priorities and aging as before, but their own slot and worker (`nodellm-audio`) in
  `JobEngine`. One synthesis at a time; STT, images, tokenizer calls and generation stay in the inference lane (STT still finishes before its LLM job starts, a master job still
  preempts client generation, TTS jobs are never preempted). Cancel works as before.
- **CPU contention.** The voice engine's thread count is fixed when it loads (sherpa-onnx), so it cannot be lowered while a generation runs. Instead the automatic synthesis
  threads are capped at `SpeechThreads.CONCURRENT_SYNTHESIS` = 2 always (the earlier measurements: 2 to 4 threads within 15 percent); the master's explicit setting still wins.
- **Speakers.** `Speaker.stream(language, done)` returns a `SpeechStream` (`add(sentence)`, `finish()`) or null when the voice cannot stream (a platform engine): then the whole answer is
  spoken from the `speak` event as before. `NeuralSpeaker` keeps one sentence queue per answer, synthesises one chunk at a time (the `BufferedPlayer` plays one while the next is
  ready) and reports `done` after `finish()` and the last chunk. `SharedSpeaker` keeps its rule (the hands-free lane preempts a page read-aloud); `ChoiceSpeaker` streams only with the app's voice.
- **Phone hands-free.** `HandsFreeSession`: the first `sentence` event opens the stream and the state becomes `speaking` while the turn goes on; `speak` with `streamed` only
  finishes the stream (a voice failure ends the turn's stream for good: a turn opens at most one stream, its later sentences are dropped and its `speak` never reads the whole answer
  again; only a voice that cannot stream reads the whole `text`); `done` of the turn does not end the voice. Barge-in (confirmed speech with echo cancellation), Stop and a new turn stop the voice and cancel the model run
  (`TurnHandle.cancel`; the partial text kept follows the interrupted-turn rules, `InterruptedTurn`); a failed or cancelled turn stops the voice. Without echo cancellation the
  session stays half-duplex (deaf while it speaks). The page in the app ignores `sentence` events (the app speaks natively).
- **LAN browser hands-free.** `voice-session.js`: `sentence` starts the speech (state `speaking`) and emits `speak-sentence`; `speak` with `streamed: true` emits `speak-finish` when the stream is open and nothing otherwise (never a whole-answer read, also not after a failed voice); barge-in, a failure and
  Stop cancel the voice and the turn; a refused sentence or an ended stream silences the rest of that turn (one stream per turn). `handsfree.js` queues the sentences on one output (node voice with its own look-ahead of two requests, or the
  browser voice) and ends the speech after the stream is finished and the last sentence played.
- **No automatic reading in a normal chat** (owner rule, 21 Dec 2026: "the model must not speak in normal chats, only in live mode"). The former chat auto read-aloud (`speakAnswers`
  preference, `speech.observe`) is removed: a typed chat never speaks by itself. Only the manual "Read aloud" action of a message and hands-free speak. An old stored `speakAnswers` value
  is ignored by the node (`PersonalProfile.RETIRED_SPEAK_ANSWERS`: accepted from an old client, never returned, dropped on the next save).
- **Tool calls.** The reply becoming a tool call: only the visible prose before the markup was announced and spoken. The approval notice is spoken by the page lane, which `SharedSpeaker`
  refuses while a hands-free answer is still being read (the notice is then shown only): a known limit.
- **Known limits.** A draft read before the run started correcting (the first turn of a run is streamed until a correction begins) may be replaced by a different final answer: the sentences
  not read yet are then spoken and the read ones are not repeated, but the two parts may not join smoothly. Not measured on a phone: the effect of
  the concurrent synthesis on tokens per second (host hint below), first-audio latency, the audio lane with the real runtime.

- **Host contention hint (relative only, x86 host with 12 cores, not the phone).** Qwen3-0.6B Q8_0 generation with 8 threads (llama-completion, 160 tokens, 3 runs): about 38.5 to 39.4 tokens/s alone;
  with the real Supertonic engine synthesising back to back beside it: 1 thread 36 to 38 (first run 31), 2 threads 27 to 31, 4 threads 14 to 19. So two synthesis threads cost the generation about 25 percent
  when both saturate the CPU, four threads about 55 percent: the reason for the cap of 2. The phone has fewer and heterogeneous cores: the real cost must be measured there (`TtsContentionLoad` is the host load generator).

## Queueing: every node-side speech operation goes through the global queue

STT, TTS and VAD whenever they run on the node (not in a remote client) are jobs in the node's priority queue.
There is no side path that calls the native engine directly.

Where the queue lives today: `core/PriorityScheduler` with `QueuePolicy` (endpoint priority, key priority, aging).
Master jobs form a FIFO lane picked before any client and sit outside client queue limits; no running job is
preempted. `JobEngine` owns the scheduler used by chat, completions and token calls; each job carries an endpoint
name from `Endpoints.known`.

`ImageEngine` used to have a private `PriorityScheduler`; since 17 Dec 2026 image jobs are native jobs on the same `JobEngine`
(see below), so master priority and client priorities apply across chat, tokens, images and speech.

Phase 3 plan (implemented, see "Phase 3: what exists"):

- Add endpoints `audio.transcriptions` and `audio.speech` to `Endpoints.known` so the master can set their priority
  like any endpoint (persisted by `QueuePolicy`).
- Add to `JobEngine` a small generic "native job" path next to generation and control jobs (same pattern as
  `ControlWork`): `submitSpeech(identity, endpoint, work)` calls `scheduler.submit(identity, endpoint)`, and the single
  inference worker picks it with `scheduler.next`, runs `SpeechToText.transcribe`, and calls `scheduler.finish`.
  Scopes (`inference:submit`, `jobs:read`, `jobs:cancel`), per-user limits and queue-full errors are inherited.
- Cancel: `JobEngine.cancel` already marks the job cancelled; a queued job simply never starts, a running one calls
  `SpeechToText.cancel()`; the engine returns the slot only when the native call has returned.
- Thread cap: `SpeechThreads.cap` (half the cores, at most 4) is the default for `WhisperSpeechToText`, so a
  transcription cannot take every core. Because the worker runs one job at a time (or the slot count the loaded
  runtime allows), speech and LLM generation never run concurrently unless the master raises the slot count; this is
  also what makes the LLM job wait for STT in the chain. RAM for the STT model is accounted with the other models
  (model library kind `stt`, weights from the file size) and shown in the memory breakdown.
- Authorization stays with the node: the HTTP route authenticates the key, derives the identity and submits; the
  audio, the model and the transcript cannot grant tool or access permissions.

## Phase 3: what exists (host verified, device NOT verified)

- **Native jobs in `JobEngine`** (`NativeWork.kt`): `JobEngine.submitNative(identity, endpoint, NativeWork)` queues a blocking native call in
  the one global scheduler. The single inference worker picks it like any job (master lane first, endpoint and key priority, aging,
  queue limits, per-user limit), runs it, and returns the slot only when the call has returned. `JobEngine.cancel` stops a queued job (it
  never starts) or asks a running one to stop (`onCancel(running)`); `close()` cancels all. The worker runs a native job inline, so speech and
  LLM generation never overlap (this is also what makes the LLM job wait for STT).
- **Endpoints**: `Endpoints.AUDIO_TRANSCRIPTIONS` (`audio.transcriptions`), `AUDIO_SPEECH` (`audio.speech`, reserved), `IMAGES` (`images`) are in
  `Endpoints.known`, so the master sets their priority like `chat`. The master UI lists only the endpoints in `web/node-settings.js`.
- **Images moved**: `ImageEngine(backend, attachments, jobs: JobEngine, ...)` no longer owns a scheduler or worker thread; image jobs are native
  jobs. Same priority, cancel (backend cancelled only while running) and progress semantics. `/api/jobs` now lists image and speech jobs too.
- **Service**: `SpeechService` (`SpeechService.kt`) submits one `SpeechJob` per utterance (`await`, `cancel`, `state`, outcome Done / Failed /
  Cancelled). `SpeechEngineHolder` loads the model lazily inside the queued job and reloads when the configured path changes. Failures give
  clients a generic text (the engine's message can name device paths).
- **HTTP**: `POST /v1/audio/transcriptions` and `POST /api/voice/turn` (multipart, WAV only, 16 MiB, 600 s), shapes in `docs/api.md`.
  Decoding is `WavDecoder` (no dependency): PCM16/24 and float32 WAV, channels averaged, 8-192 kHz. A chunk size of 0xFFFFFFFF (streaming writer)
  runs the data chunk to the end of the upload; a chunk that claims more bytes than the upload holds is refused as damaged (400), and every
  malformed input is an `IllegalArgumentException` (a 4xx, never a generic error). Anything else is a 415 listing the supported
  list (Android and the host have no common decoder; the web recorder must produce WAV). `MultipartForm` is a small bounded reader.
- **Voice turn** (`VoiceTurn.kt`, `VoiceRoutes.kt`): a pull-based state machine plus an SSE stream. STT is queued at request time; the LLM
  stage (`ConversationRoutes` run, same permission checks as a typed message, as the same identity) starts only when the STT job succeeded
  with a non-empty transcript; `answer`, `speak`, `done` only after the run completed. A failure or cancel names the stage and stops the chain;
  an abandoned stream (no reader for 30 s) cancels it. Node-side TTS does not exist: `speak` tells the client to use platform voices, and a TTS job on
  `audio.speech` would be enqueued at that point.
- **Wiring**: Android `NodeRuntime` (`speechSettings`, `speechEngine`, `speech`; `AndroidSpeechLibrary` checks CPU dotprod before
  `System.loadLibrary("nodellm-stt")`, and a CPU without it reports "Speech-to-text is unavailable on this device"); host `HostSpeech` with
  `--stt-model` and `--stt-library` (default `build/stt-host/libnodellm-stt.so`). The Android model path comes from the model library's
  `ActiveSpeechModel` (master's selection); the host uses `--stt-model`.
- **Checks** (host, `tools/kotlin-checks.txt`): `SpeechQueueChecks`, `VoiceTurnChecks`, `TranscriptionRouteChecks` (the last runs the real
  engine on `jfk.wav` through the route when the library and `ggml-tiny.bin` are present, otherwise prints SKIP), plus the unchanged
  `ImageEngineChecks` and `ImageRoutesChecks` on the shared queue.
- **Known limits**: `stt.cancel()` before the native call starts a transcription is dropped by the engine (it resets its flag at start), so such a
  cancel only takes effect through the discarded result, not by stopping early; a cancelled job's result is always discarded. The master's own
  voice from the phone WebView uses the JSON-only native channel, which cannot carry audio or streams: phase 4 needs its own binary path.
  A response in `text` format relies on the server adapters honouring a `Content-Type` header on the reply (host yes; NanoHTTPD on the phone
  not verified).

## Phase 2 and later (design)

- TTS read-aloud uses the platform engine (Android `TextToSpeech`; host `espeak-ng`, present on the dev machine)
  behind a `TextToSpeech` adapter, queued after the LLM job as described above. When it runs on the capturing
  side (the platform engine on the client device), the queue rule applies only if the node renders the audio.
- Hands-free: the client captures audio, runs VAD (a lightweight local detector or whisper.cpp's Silero VAD on the
  device that records) and cuts utterances; it sends one utterance at a time. Barge-in stops playback and cancels the
  chain; echo cancellation relies on the platform voice-communication audio source on Android and browser
  `echoCancellation` constraints on the web. Screen-off use needs a microphone foreground service, which needs its
  own permission, notification and policy review.
- Neural TTS (phase 5) only after the owner chooses a model and license.

## Phase 4: hands-free, phone side (17 Dec 2026; compiled and host-checked, NOT verified on a phone)

The master's page cannot carry audio over the JSON-only channel, so on the phone the app captures the microphone itself and
runs the voice turn in process. The page only sends commands and renders the events. The pipeline contract above is unchanged:
capture, VAD, segmentation and resampling are local and not queued; then one voice turn = STT job (global queue, master
priority) then LLM job only after STT succeeded then speak only after the LLM job completed.

Code: `gateway` (platform-agnostic, host-checked) `UtteranceSegmenter` (+ `VadParameters`), `DigitalSilenceWatch`, `HandsFreeSession`
(state machine and ports `AudioCapture`, `TurnStarter`, `Speaker`, `HandsFreeOutput`), `HandsFreeProtocol`, `VoiceTurnPump`,
`SpokenText`; `VoiceRoutes.startInProcess` / `Gateway.startVoiceTurn` is the same code path as `POST /api/voice/turn` (same checks,
same queue, same identity rules), without HTTP. Android: `AndroidAudioCapture`, `AndroidSpeaker` (over `SpeechEngine`), `VoicePort`.

### Voice activity detection and segmentation (the browser mirrors these numbers)

Input is PCM16 mono 16 kHz, cut into frames of 320 samples (20 ms) whatever the chunking of the input. Per frame:

- level = `20 * log10(rms / 32768)` dBFS, rms over the frame, floor -120 for digital silence (all samples exactly zero).
- Calibration: the first 10 frames (200 ms) are never speech; the noise floor becomes their mean level, clamped to [-90, -40] dBFS.
  Before that it is -60. Calibration frames go to the pre-roll buffer.
- A frame is voiced when `level >= max(floor + 12 dB, -56 dBFS)` (the absolute minimum was -48 until 18 December 2026: far-field speech on a route without gain control, such as VOICE_RECOGNITION on the test phone, sits near -50 dBFS and never reached it).
- Floor update after the voiced decision, per frame: voiced frame: no change, except after 250 consecutive voiced frames (5 s without a
  gap, steady noise rather than speech) when `floor += 0.05 * (level - floor)`; unvoiced and `level < floor`: `floor += 0.3 * (level - floor)`;
  unvoiced and `level >= floor`: `floor += 0.02 * (level - floor)`. The floor never goes below -90.
- Not speaking: unvoiced frames go to a pre-roll ring of at most 15 frames (300 ms). A voiced frame starts a candidate (frames kept);
  unvoiced frames inside a candidate are kept and counted as a gap; more than 5 consecutive unvoiced frames (100 ms) abandon the candidate
  (its frames return to the pre-roll). When the candidate holds 8 voiced frames (160 ms) speech is confirmed: `SpeechStart` is emitted and the
  segment is pre-roll + candidate. Shorter bursts (clicks) never emit anything.
- Speaking: every frame is appended. 30 consecutive unvoiced frames (600 ms, hangover) end the utterance; the trailing silence is trimmed to
  10 frames (200 ms). A segment with fewer than 8 voiced frames is dropped, unless it closes a split part (see below). The utterance holds samples only (no resampling needed on the phone).
- Maximum length: at 1000 frames (20 s) the segment is emitted as a split utterance (`split = true`) and speech continues in a new segment.
  The hands-free session joins split parts of one speech into a single turn (up to 60 s, then it sends what it has).
  A split part is always closed by a final utterance (`split = false`) even when the speech after the split has fewer than 8 voiced
  frames: `UtteranceSegmenter` and `voice-vad.js` emit that tail, so no part is held for an unrelated utterance. The phone session and
  `handsfree.js` clear any held part when a run starts or stops. Regression: `UtteranceSegmenterChecks` and `HandsFreeSessionChecks`
  (sweep of speech lengths around the split point), `tools/voice_audio_checks.mjs` (VAD 6).
- Digital silence: zeros after the route delivered signal in this session (2 s in dictation, 20 s in hands-free, which idles for long and may hear a noise-gated microphone that is exactly zero between words; the same 20 s while no signal was seen yet, since the route selector already probed it) mean the microphone is switched off in the phone's privacy settings: session error with
  "The microphone returned only digital silence. It may be turned off in the phone's privacy settings (Quick settings > Microphone access)."

Host checks (`UtteranceSegmenterChecks`) use synthetic PCM: silence, quiet and loud steady noise, a speech-like signal (150 Hz with harmonics,
4 Hz modulation), clicks of 40 to 140 ms (ignored) and 160 ms (accepted), two clicks 500 ms apart (ignored), pauses of 400 ms (one utterance)
and 900 ms (two), 45 s of speech (20 + 20 + rest, one start), identical events for chunk sizes 1 to 4096, floor adaptation to steady noise.

### State machine

States: `idle`, `listening`, `transcribing`, `answering`, `speaking`, `waiting`, `error`. One turn at a time. `waiting` is a wait, not a
turn: it is shown on top of the turn state (see "Wait from the page" below).

| From | Trigger | To / action |
| --- | --- | --- |
| idle, error | `start` | `listening` (announced when the microphone is open); a capture that cannot open gives `error` |
| listening | utterance ready | start a voice turn, `transcribing` |
| transcribing | turn event `answering` | `answering` |
| transcribing, answering | speech confirmed (`SpeechStart`) | cancel the running turn (DELETE semantics: the page gets that turn's `cancelled` event naming its stage, `stt` or `llm`), `listening`; the new utterance then starts a new turn. Events of the cancelled turn no longer change state and it never speaks |
| answering | turn event `speak` | `speaking`: the answer is read with the platform voice (nothing is spoken while the model generates) |
| speaking | speech confirmed (barge-in) | stop the voice at once, `listening`, the new utterance starts a new turn. Capture stays on while speaking (echo cancellation on) |
| speaking | voice finished | `listening` (a voice problem, for instance no voice for the language, returns to `listening` with a message) |
| transcribing, answering | turn event `failed` or `cancelled` | `listening` (message = failure text, stage in the forwarded event); the loop goes on, later stages were never started |
| any running state | `stop`, app not visible, permission revoked, capture read error, microphone muted, page reload (new port), activity destroyed | cancel turn, stop voice, release microphone and effects; `idle` for a stop, `error` with the reason otherwise |
| any running state | `handsfree.wait` (reason `approval` or `question`) | shown as `waiting` (with `reason`); the turn keeps running underneath. Utterances are dropped (no turn), speech neither cancels the turn nor stops the voice, capture keeps running. Ignored when no session runs |
| waiting | `handsfree.resume` | the turn state underneath is shown again; no-op when no wait is set |

Rule for speech while a turn is running: the new speech wins. The running turn is cancelled (its stage is reported) and replaced; there is never
more than one live turn. The cancelled STT job is dropped from the queue (or its result discarded when already running), so no LLM job starts for it.

### Capture (Android)

`AudioRecord`, `MediaRecorder.AudioSource.VOICE_COMMUNICATION`, 16 kHz mono PCM16, 40 ms reads. `AcousticEchoCanceler` and `NoiseSuppressor` are
attached and enabled when `isAvailable()`; the first `listening` state carries `echoCancellation`, `noiseSuppression` (attached and enabled) and
`echoCancellerAvailable`, `noiseSuppressorAvailable`. Whether they work per device is unknown until tested on the phone; without them barge-in relies on the
VOICE_COMMUNICATION path and may trigger on the phone's own voice. The capture runs inside the app's single microphone gate (`NodeRuntime.microphoneGate`,
`VisibleExclusive`): it needs the visible app, it excludes the microphone tools while it records (they answer "already in use"), and it stops and reports when
the app is no longer visible (Android blocks microphone use from the background without a microphone foreground service, which the app does not declare).
`RECORD_AUDIO` is requested when the master starts hands-free (request code 90, `MainActivity`); denial gives an `error` state with an explanation.

### Port protocol (`nodellm:voice-port`)

Same delivery as `SpeechPort`: a `WebMessagePort` posted after every load only to `https://nodellm.local`, handshake message `nodellm:voice-port`.
JSON text only, no audio. Incoming messages are capped at 40 KiB (request object at 32 KiB), must be strict JSON objects; anything invalid is ignored.

page to app:

- `{"type":"handsfree.start","language":"it","request":{...}}`: `language` optional (tag such as `it` or `en-US`; STT hint and fallback voice language,
  absent = auto), `request` required object with the conversation-run options of `POST /api/voice/turn` (`chat`, `project`, `tools`, `skills`, `model`,
  `parameters`, `previousRun`; `messages` is refused). Ignored while a session runs (the state is re-announced).
- `{"type":"handsfree.request","request":{...}}`: replaces the options for the next turns of the running session (for example a new `chat` id).
- `{"type":"handsfree.stop"}`.
- `{"type":"handsfree.wait","reason":"approval"|"question"}`: the run waits for the person on screen. Any other reason, a missing reason or a
  non-string is refused (the message is ignored). Sending it again only changes the reason. See "Wait from the page".
- `{"type":"handsfree.resume"}`: the run no longer waits. Ignored when no wait is set.

app to page:

- `{"type":"handsfree.state","state":"idle|listening|transcribing|answering|speaking|waiting|error","message"?:"...", "reason"?:"approval|question", ...}`;
  the first `listening` carries the capture features listed above. `message` explains an `error`, a failed turn, or a voice problem. `reason` is
  present with `waiting`.
- `{"type":"handsfree.level","dbfs":-42.5}`: the microphone level in dBFS of the samples since the previous report, at most 10 times a second while a
  session runs (not after stop, not while idle). The phone computes it from the captured samples; the page maps it to the same indicator as the browser
  transport (0 at -60 dBFS or below, 1 at 0 dBFS, `levelOfDb` in `voice-vad.js`) and shows it in the hands-free panel. Silence reads -120 dBFS.
- `{"type":"voice.event","event":"<name>","data":{...}}` for every voice turn event, exactly the SSE events and JSON `data` of `POST /api/voice/turn`
  (`start`, `transcribing`, `transcript`, `answering`, `answer`, `speak`, `done`, `failed`, `cancelled`; see `docs/api.md`). A start the node refuses (queue
  full, no speech model, denied) arrives as `failed` with stage `stt` and the HTTP error code. The page should render the transcript and the answer from these
  events and must not speak itself on the phone: the app reads the answer (`speak`).

Wait from the page: the page sends `handsfree.wait` once when the chat's run enters `WAITING_APPROVAL` or `WAITING_USER` and `handsfree.resume` once
when it leaves (a change of reason between the two sends `handsfree.wait` again). A session started while the run still waits gets the wait at once. A
When a wait starts and when it resumes the segmenter drops its partial utterance but keeps the learned noise floor, so speech begun during a wait, and its tail, never becomes a turn, and a soft answer right after resume is still heard (a fresh segmenter would calibrate its floor on that speech). `handsfree.stop` during a wait (the Stop control, Escape, a hidden page) releases the microphone and clears the wait in the app; the page does not send resume for it. Leaving the chat (a chat switch, a new chat, sign-out) or following another run forgets the wait the page held for the old run: the page sends `handsfree.resume` first when a wait was pending and then `handsfree.stop`, and an older run's follower no longer reports waits. The browser transport
uses the same wait (`waiting` in the same reducer) without messages. Host-checked with fakes (`HandsFreeSessionChecks`, `HandsFreeProtocolChecks`,
`tools/voice_session_checks.mjs`); not verified on a phone.

Start rule (17 Dec 2026): capture starts only from a genuine user click on the hands-free toggle (`isUserGesture`, a trusted event) in the
current page session. Nothing else starts it: no restore on load, no return from a hidden page, no port reconnect, no script-dispatched click. On the phone
`handsfree.start` is sent only by that click, and `VoicePort` never starts a session on attach or reconnect (attach only stops the previous one). The
composer's dictation guard reads the `handsfree-change` event ({active, state}) that the toggle's UI dispatches, not the panel.

Stop conditions: `handsfree.stop`, app not visible, permission revoked, page navigation or reload (the old session is stopped before the new port opens),
port closed, activity destroyed. The master has no sign-out; a client page does not use this port. The page should send `handsfree.stop` itself on any local sign-out.

### Spoken text

The in-process hands-free voice turn passes its language through `VoiceRoutes.engineLanguage`: a regional tag such as `it-IT` becomes its
primary code (`it`), `auto` and no language mean detection. The engine accepts only `[a-z]{2,3}` codes.

`SpokenText.sentences` drops code blocks, inline code, URLs, images, tables, formulas and markup and cuts sentences of at most 300 characters; the engine
queues them in order. The voice language is the detected language of the `speak` event, else the `start` language, else the device default.

### Verification (phase 4 phone side)

Host (`tools/kotlin-checks.txt`): `UtteranceSegmenterChecks`, `HandsFreeSessionChecks` (fakes for capture, turn and voice: full turn, barge-in, speech during
transcribing and answering, failed turn, voice problem, stop, restart, capture failures, muted microphone, long speech, request update,
waits: an utterance or echo during a wait starts no turn, speech does not cancel or barge in, resume restores the turn state, stop during a wait releases the microphone),
`HandsFreeProtocolChecks` (protocol validation and caps, wait and resume commands with their refusals, message shapes, level message, spoken text, the pump with the real queue: STT before LLM, refused start, cancel at stage `stt`),
`AudioLevelChecks` (dBFS of PCM16, the level throttle: first chunk at once, at most 10 reports a second, window of all samples since the last report, reset), and
`HandsFreeSessionChecks` levels with an injected clock, and a soft answer right after a wait. `tools/voice_session_checks.mjs`: the app level moves and renders the indicator, and chat-switch forgetting sends resume once.
Not verified: everything on the phone (AEC and noise suppressor availability and effect per device, whether barge-in triggers on the phone's own voice, VAD thresholds with the
real microphone, the permission flow, port delivery, TextToSpeech in Italian, behavior with the screen off or the app backgrounded (it stops), latency of the whole loop with a real
model, interaction with the microphone tools).

## Phase 4 web: hands-free in the chat page (17 Dec 2026; host-checked, NOT verified in a real browser or on a phone)

The chat page runs the same loop as the phone, with two transports and one state machine. It is the web client of the protocol above; it does
not change the phone side. Everything is in `web/` and checked by `tools/voice_*_checks.mjs` (node, fake transports).

Files: `voice-audio.js` (streaming resampler to 16 kHz, PCM16 WAV encoder), `voice-vad.js` (segmenter, numbers as in the phone section),
`voice-sse.js` (`text/event-stream` parser), `voice-turns.js` (POST `/api/voice/turn`, SSE, DELETE), `voice-session.js` (pure state machine,
phone state names), `handsfree.js` (controller: lifecycle, effects, tickets), `handsfree-chat.js` (chat sink and composer binding),
`handsfree-ui.js` and `handsfree.css` (toggle, status panel, Stop), `voice-capture.js` with `voice-capture-worklet.js`, `voice-port.js`.

Transport A (browser, PC or LAN page without the app port):

- `getUserMedia({audio:{echoCancellation:true,noiseSuppression:true,autoGainControl:true}})`, audio only. The AudioWorklet is a same-origin
  module (`/voice-capture-worklet.js`): the page CSP has no inline scripts, so an inline module would be refused. `ScriptProcessorNode` is used only
  when `AudioWorklet` is missing. Samples are resampled to 16 kHz and cut by the same segmenter as the phone.
- Each utterance is one WAV file (`file`), with `language` omitted (auto) and `request` = the chat's run options: `tools`, `parameters`,
  `skills`, `previousRun` (the last complete answer of the chat), `project` and `chat` when the tools need them. `messages` is never sent:
  the transcript is the user message.
- Events are parsed from the SSE stream and tagged with the turn's ticket. `transcript` appends the user message, `answer` appends the assistant
  message (with its `run`), `speak` reads the answer with `speech-output.js` (sentence by sentence, after the complete answer), `done` ends the turn.
  Messages are appended once, from these events, through the chat's own message list and save path.
- Barge-in: speech while speaking cancels the speech; speech while transcribing or answering sends DELETE `/api/voice/turn/{id}` (at once when the
  node has named the turn, otherwise on its `start` event) and the new utterance starts after pending cancels finished (two active turns per user).
  The per-user limit of HTTP voice turns (two) is reserved atomically before the turn is created (`VoiceTurnSlots`); a refused start or an ended
  stream releases the slot once. The in-process hands-free turn has no per-user limit (one live turn by construction).
  Events of a cancelled turn are dropped by ticket.
- Microphone errors are explicit: no secure context, permission denied, no device, device busy, pipeline failure. Digital silence for 2 s stops the session
  with the phone's message.

Shared request and run follower: the turn's `request` is built by the same run builders as a typed message (`runBody`, `runRequest` in
`conversation-session.js`), with `previousRun` instead of `messages`. On `answering` the page attaches the chat's own run follower
(`attachVoiceRun` in `chat.js`), so tool cards, approval cards and question cards render as in a typed chat; the `answer` event does not add
a second message. Node contract: `ConversationRoutes` accepts `previousRun` with or without tools when the request carries exactly one new message,
which the voice route injects. Limit: a chat whose last answer has no run id (a plain completions answer) gives no `previousRun`, so the next voice
turn starts without that history.

Approval and questions: while the run waits (`WAITING_APPROVAL` or `WAITING_USER`) the status shows "Waiting for your approval on screen" or
"Waiting for your answer on screen". The approval sentence "I need your approval on the screen." is spoken once per run; a question is read once
with its three options. Speech and utterances do not cancel or start a turn during the wait. Approval and answers are given on screen only.
In the app transport the notices are spoken through the app's speech adapter (`speech-output.js`, `nodellm:speech-port`, Android `TextToSpeech`),
with the same text and once per run. If the app speech port is not attached, the notice is shown only; the browser never reads it on the phone.
Speaking a notice is not a voice-port message: the phone is not told that the page is speaking or waiting (see the limits below).

Transport B (inside the app, when `nodellm:voice-port` is delivered): the page sends `handsfree.start` (no `language` unless one is set) and
`handsfree.stop`; it renders `handsfree.state` (`idle`, `listening`, `transcribing`, `answering`, `speaking`, `waiting`, `error`) and `voice.event`, through the
same reducer and the same chat sink. The page never captures audio on the phone and never speaks a turn's answer there (the app reads `speak`);
it speaks only the approval and question notices, through the app speech adapter. An app state `idle` or `error` ends the page session.

State machine (both transports): `idle`, `listening`, `transcribing`, `answering`, `speaking`, `waiting`, `error`, as in the phone table. Rules: STT is started
on the utterance, the LLM only through the node after STT succeeded, speech only after the `answer` (`speak` event). A failed or cancelled stage
stops the chain and shows its stage in the notice.

Stop rules: the Stop control, Escape, a hidden page (`visibilitychange`), a chat switch, sign-out (`api.onUserReset`), a typed message, a fatal
capture or microphone error. Every stop cancels the running turn and the speech, sends `handsfree.stop` in the app and releases every microphone track
and the audio context.

Known deviations and limits: the browser cannot reach the phone's native acoustic path, so echo cancellation depends on the browser's
constraints; the page shows the last transcript, not a partial one; the answer appears in the chat after the run completes (no live streaming
into the chat while hands-free runs); the chat's previous-run context needs the node to accept `previousRun` without tools (the same run route).

Limits of the wait notices (17 Dec 2026, host-checked in `tools/voice_session_checks.mjs` and the phone Kotlin checks, not verified on a phone):
- Both transports: while the run waits (`WAITING_APPROVAL` or `WAITING_USER`) utterances start no turn and speech does not cancel the run. The browser
  says "Answer on the screen first." when an utterance arrives during the wait. In the app transport the same wait is sent as `handsfree.wait`, so the
  echo of the page's notice is dropped on the phone too (no turn, no cancel, no barge-in); capture keeps running.
- The wait is not the same as the phone's microphone state: the phone keeps capturing and segmenting during a wait, so a long wait keeps the
  microphone open. The notice text is still spoken by the page's speech adapter, which the phone does not see as a turn.
- The notice is spoken as a separate utterance from the answer and is not queued with a turn; if an answer is being spoken at the same
  moment, the two may overlap on the phone (`TextToSpeech` queueing in the app is not verified).
- A failed notice speech is silent: the wait stays on screen, nothing else changes.
- A wait is delivered to the app only while a session runs: when the page starts a session during a wait, it sends `handsfree.wait` right after
  `handsfree.start`. Whether the wait is still current is decided by the page's run follower. A chat switch forgets the followed run (see
  "Wait from the page"), so a stale follower cannot re-arm a wait; a follower of a run that stops waiting clears it at its next observation.

Verification (host): `tools/voice_audio_checks.mjs` (resampler, WAV bytes, VAD onset, clicks, hangover, split parts, chunk independence, noise floor,
digital silence, levels), `tools/voice_sse_checks.mjs` (parser: split at every byte, CRLF and CR, comments, multi-line data, incomplete tail, UTF-8),
`tools/voice_turns_checks.mjs` (request shape without messages, ticket order, DELETE on cancel and ordering of the next POST, refusals, lost connection),
`tools/voice_session_checks.mjs` (state order, stale tickets, barge-in, failure, stop, app transport, capture failure, split join, silent microphone,
Stop, Escape and hidden-page rules, waits and resume in both transports, restart during a wait). All run in `tools/check-web.sh`.

Not verified: a real browser (AudioWorklet and echo cancellation per browser), the microphone permission flow, speech output on PC voices, the app port
delivery and behavior of the phone side with the page, latency of the loop with a real model, and any phone run.

## Dictation: composer microphone in the app (17 Dec 2026; host checked, compiled for Android, NOT verified on a phone)

The composer's dictation (press and hold, slide left to cancel, slide up to lock) reaches the phone over the same
`nodellm:voice-port` as hands-free, but it is a different feature: the app records once, the node transcribes once,
and the page only receives text. The app never sends anything to the chat; the page puts the text in the composer.

Code: `gateway` (platform-agnostic, host-checked) `DictationSession` (state machine; ports `DictationDevice`,
`DictationOutput`), `DictationTranscriber` (`QueuedDictationTranscriber` over `SpeechService`), `DictationProtocol`
(parse and encode). Android: `PhoneDictation` (device checks, permission prompt, output), used by `VoicePort`, which routes
`dictation.*` messages to it; capture is the same `AndroidAudioCapture` on `NodeRuntime.microphoneGate`.

### Contract

page to app (JSON text, at most 4 KiB, strict JSON objects; anything else is ignored):

- `{"type":"dictation.query"}`: answered with `dictation.capability`.
- `{"type":"dictation.start","language"?:"it"|"it-IT"}`: starts recording. `language` is a BCP-47-shaped tag; absent means the master's
  speech language preference (`SpeechLanguage.preferred`). Both apply only to a multilingual model.
- `{"type":"dictation.stop"}`: ends the recording and submits ONE transcription.
- `{"type":"dictation.cancel"}`: discards the audio and any queued or running job. No event is sent.

app to page:

- `{"type":"dictation.capability","available":true,"maxMs":60000}`, or `{"type":"dictation.capability","available":false,"reason":"NO_MODEL"|"STARTING"|"STT_UNAVAILABLE","code":"NO_MODEL"|"ENGINE_UNAVAILABLE","detail":"the node's reason text","maxMs":60000}`.
  `code` equals `/api/capabilities` `speechToText.code`; `detail` is the same text Status shows (`SpeechEngineHolder.unavailable()`); the page should show it, not a fixed hint, for `STT_UNAVAILABLE`.
  `maxMs` is always present: the recording cap in milliseconds (`DictationSession.MAXIMUM_SECONDS`); the page uses min(its cap, `maxMs`).
  Available only when an active speech model is selected, its file exists and the engine can load (`SpeechService.unavailable()` is null).
- `{"type":"dictation.level","dbfs":-42.5}`: level of the samples since the previous report, at most 10 times a second
  (`LevelReporter`, the hands-free throttle and dBFS). Silence reads -120 dBFS.
- `{"type":"dictation.transcript","text":"..."}`: the trimmed text of the one job. Never sent automatically: the page only fills its text box.
- `{"type":"dictation.error","code":"...","message":"..."}` with one of these codes:
  - `PERMISSION_DENIED`: RECORD_AUDIO not granted, or revoked while recording.
  - `MIC_MUTED`: only digital silence (all-zero samples at stop, or two seconds of it after signal while recording, six before any signal; same text as hands-free). The session calls `AudioCapture.routeFailed()` so the dead route is forgotten.
  - `MIC_BUSY`: hands-free is listening, or a dictation is already recording or transcribing.
  - `MIC_FAILED`: the capture could not open or stopped (no audio on any route, read error); the message is the phone's own text and the web page shows it.
  - A transcription cancelled by anyone but this session is `TRANSCRIPTION_FAILED` "The transcription was cancelled." (no 90 s hang).
  - `NO_SPEECH`: the segmenter confirmed no speech, or the engine returned blank text.
  - `STARTING`: capability only. The node has just started and is still reading the model library (`NodeRuntime` warm-up thread); `available` is false with detail "Speech model is loading…". Ask again shortly; it is not "no model".
  - `NO_MODEL`: no speech model is selected, or the selected file is missing.
  - `STT_UNAVAILABLE`: the engine cannot run (native library or CPU); `message` is the node's reason.
  - `QUEUE_REFUSED`: the speech queue refused the job (full).
  - `TIMEOUT`: the queued transcription did not finish within the wait.
  - `TRANSCRIPTION_FAILED`: the engine ran and failed; `message` is the engine's own text.
  - `NOT_VISIBLE`: the app is not visible when the start is refused, or stops being visible while recording.

### Behaviour

- Refusals are checked in this order and queue nothing: hands-free listening (MIC_BUSY), visible app (NOT_VISIBLE), permission
  (PERMISSION_DENIED; `PhoneDictation` requests it with request code 90, the hands-free prompt, and starts after a grant), speech model (NO_MODEL or STT_UNAVAILABLE).
- Recording runs in the app's microphone gate (`VisibleExclusive`): it needs the visible app and excludes the microphone tools.
  Levels and the silence rule are the hands-free ones (`AudioLevel`, `DigitalSilenceWatch`); speech confirmation is the segmenter's
  (`UtteranceSegmenter`). Without a confirmed speech segment (a click is not one) the recording ends as NO_SPEECH and no job is queued.
- The whole recording is submitted once; the engine's own VAD and hallucination filter apply as for every transcription.
- The recording is capped at 60 seconds (`DictationSession.MAXIMUM_SECONDS`, the hands-free turn limit). At the cap it is submitted as if
  stopped, and audio after the cap is ignored. The same cap is announced as `maxMs` (60000) in `dictation.capability`; the page records
  for min(its own cap, `maxMs`).
- `stop` submits exactly one job through `SpeechService.submit` for the master identity: the global queue, master priority and the active
  speech model apply. A second stop while transcribing submits nothing; a start while recording or transcribing is MIC_BUSY.
- `cancel`, a page detach (new page load), port release and app stop cancel the queued job (`SpeechJob.cancel`) and release the microphone.
  A result that arrives after a cancel is dropped.
- Dictation holds the speech engine pin (as hands-free does) from start until its job is queued or the recording ends.
- Capture source (`AndroidAudioCapture`, `CaptureSource`): `CONVERSATION` is the default and the hands-free and dictation source
  (VOICE_COMMUNICATION, echo canceller and noise suppressor attached when offered; unchanged). `RAW` reads with no effects: UNPROCESSED
  when `AudioManager` reports `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED` as "true", otherwise MIC (which may still carry platform
  processing). The choice is per capture (the constructor's last parameter); the gate, visibility, permission and digital-silence
  rules are the same. The `ready` extras name the source (`captureSource`). Intended for unprocessed level measurement; not yet used by a tool.
- Mutual exclusion: `dictation.start` while hands-free listens is refused with MIC_BUSY. A hands-free start while dictation holds the
  microphone is refused with `dictation.error` MIC_BUSY on the same port; the hands-free state is not changed.

### Checks (host)

`DictationSessionChecks` (`tools/kotlin-checks.txt`, fake capture, device, output and transcriber): capability reasons; refusals in order with
no capture and no job; capture refused or failed (MIC_BUSY, NOT_VISIBLE, PERMISSION_DENIED from the device state); one job per stop with the
language passed through; no job on silence; MIC_MUTED for all-zero audio and for two seconds of zeros; cancel drops the job and a later result;
second start refused; a refused submit; engine failure and a cancelled job; the level throttle (at most 11 reports over one second); the 60 second
cap (exactly one job of exactly 60 s, audio after it ignored). Over the real speech queue with a fake engine: one engine job per stop, explicit
tag `it-IT` sent as `it`, master preference, English-only model gets no language, no model refused before recording, cancel stops a running engine job.
`DictationProtocolChecks`: command parsing and refusals, hands-free and dictation messages kept apart, encoded shapes and codes.
The checks run without wall-clock waits: the session takes an injectable `awaitOutcome` scheduler, and the checks run each queued
outcome wait on their own thread (`DictRig.settle`), so no assertion depends on timing. With the real queue, the wait returns when the
job's engine call ends; the only bound is the session's production timeout, which a finished job never reaches.

### Measured on the phone (18 Dec 2026, DEVICE-VERIFIED, SM-A528B, Android 11, debug APK, chat model loaded and idle, no thread sweep running, n >= 3 per cell)

Raw data: `build/screens-20261218-j/tts-bench.tsv` (77 rows: median of 3 or 5 measured runs after one warm-up, per config and text); WAV per config for listening:
`build/speech-samples/phone-s<steps>-t<threads>-<free|perf>.wav` (the 103-character text). Bench entry: debug builds only, `adb shell am broadcast -n nodellm.android/.TtsBenchReceiver
--es steps 3,5,8 --es threads 3 --es pins free,perf --es texts mid,first,long --ei reps 3 --es tag x` (own engines; files in `files/tts-bench/<tag>/`; refuses when a model job runs or free RAM < 1 GB).
CPU: cpus 4-7 at 2.4 GHz (performance), cpus 0-3 at 1.8 GHz (efficiency); no ONNX Runtime execution provider other than CPU is in the build (no XNNPACK/NNAPI symbols in the static library), so none was tried.

- Steps dominate and scale linearly (103-character text, 8.56 s of audio, 3 threads, performance cores): 2 steps RTF 0.17, 3: 0.23-0.26, 4: 0.29, 5: 0.36-0.39, 8: 0.55-0.60. Every level is faster than real time.
- Threads (steps 5, 103 characters): 1 thread RTF 0.73, 2: 0.38, 3: 0.36, 4: 0.36-0.41, 6 (spills onto the efficiency cores): 0.42. Pinning to the performance cores changes nothing at 2-3 threads and
  helps at 4 (0.36 against 0.41); 3 threads are the default (performance cores minus one). Peak RSS over the engine's baseline 270-290 MB (load 1.1 s).
- Defaults: Standard (5 steps, the engine's default; the model card gives no minimum, so 5 is taken as the floor for full quality), threads 3, performance cores. Fast (3 steps) and High quality (8 steps) are
  selectable in Models > voice (`quality` of `PUT /api/admin/models/tts`). Nobody has listened to the three levels yet; the quality claim is the engine default, not a listening result.
- Why the first measurement was RTF 1.34 (run i): the synthesis time included the time the audio sink blocked until the device had room (playback back-pressure), and the next chunk started only after the previous one
  had been played, so audio gaps were real. Synthesis time now excludes sink time (`SinkTime`), the audio goes through `BufferedPlayer` (one chunk playing, one ready) and the next chunk is submitted at once.
- Read aloud of the same 261-character Italian reply, 3 runs: first audio 1.87-1.90 s (engine, first 40-character chunk; the page adds a 60 ms burst window and the device output latency, not measured),
  sustained RTF 0.36-0.40, `AudioTrack` underruns 1 per run (the count the track reports at the end of the stream; no gap inside the reply: 23.2 s played in one run), peak PSS +298 MiB over the idle app
  (2072 MB to 2377 MB, with the chat model loaded; gate 450 MB). Skin 30.3 to 31.3 C. Gates: first audio <= 2 s PASS (thin margin), RTF <= 0.7 PASS, RAM PASS.
- Limits: the Standard level at 40 characters is 1.9 s from the 2 s gate; a hot phone raises it (steps 5 measured 1.6 s cold, 1.76 s warmed in the sweep). Not measured: quality at each level, High quality's first
  chunk (2.6 s for 46 characters, over the gate, so High quality trades first-audio latency for steps), Bluetooth output latency, several voices at once.

Chunks (`SpeechChunks`): first 40 characters, second 70, then 110, cut at sentence ends, then commas/colons, then spaces; `PageSpeech` speaks everything queued as one text (same language) so the look-ahead runs across
sentences (the page's per-sentence `speak` calls arrive within a 60 ms window). Host-verified by `NeuralSpeakerChecks` (order, bounded look-ahead, cancel), `PageSpeechChecks`, `PeakSamplerChecks`.

### Choosing the default voice (21 Dec 2026; host only, silent)

The default of a new selection is `TtsPackageManifest.defaultVoiceId` (family table `DEFAULT_VOICE_NAMES`, Supertonic: **M2**, id 6). It applies to a new selection, to the first
"Use for voice" in the web page (`defaultVoice` of the package view) and to the fallback when a stored voice no longer exists; a voice the master saved is never replaced
(`TtsModelSelectionChecks`, `tools/tts_model_web_checks.mjs`). The package has no per-language default: the style is the same for every language.

Method: nobody listened; the voices were ranked by how well the project's own STT understands them. Fixture `tools/eval/tts-voice-sentences.tsv` (15 Italian sentences with numbers,
a price, abbreviations, questions and long sentences; 8 English), synthesized by `gateway/src/test/.../TtsVoiceSweep.kt` (`TtsVoiceSweepKt`, the app's engine, speed 1.0, standard quality,
5 steps, 10 styles, 230 clips) into 16 kHz WAVs with 0.3 s padding, then transcribed by `tools/eval/tts-voice-pick.py` with `ggml-small-q8_0` (the phone's file) through
`build/stt-host/libnodellm-stt.so`, Silero VAD, full window, language forced; WER/CER by `tools/stt_wer_eval.py`. Evidence: `build/tts-voice-pick-20261221/` (`summary.tsv`, `clips.tsv`, `wav/manifest.tsv`).

| Voice | IT WER % | IT CER % | EN WER % | EN CER % | RTF (shared host) | clipped samples |
| --- | --- | --- | --- | --- | --- | --- |
| M2 | 6.77 | 1.93 | 2.86 | 3.51 | 0.24 | 0 |
| F3 | 6.77 | 4.78 | 2.86 | 3.51 | 0.16 | 0 |
| M4 | 8.33 | 4.87 | 2.86 | 3.51 | 0.15 | 0 |
| F5 | 8.85 | 5.70 | 5.71 | 4.48 | 0.18 | 0 |
| F1 | 9.90 | 2.85 | 2.86 | 3.51 | 0.17 | 8 (peak 1.02) |
| M1 | 9.90 | 4.32 | 2.86 | 3.51 | 0.36 | 0 |
| M5 | 9.90 | 4.78 | 5.71 | 4.48 | 0.16 | 0 |
| F2 | 11.46 | 4.69 | 2.86 | 3.51 | 0.17 | 0 |
| F4 | 14.06 | 5.79 | 2.86 | 3.51 | 0.17 | 0 |
| M3 | 14.06 | 8.55 | 2.86 | 3.51 | 0.15 | 0 |

Choice: M2 has the lowest Italian WER (tied with F3) and the lowest Italian CER, ties for the best English, does not clip (F1 does; M2 peaks at 0.82). No voice showed a leading/trailing silence or seconds-per-character outlier (lead at most 0.67 s, trail at most 0.78 s, 0.072 to 0.088 s per character).
Limits: WER through an STT is a proxy for intelligibility, not naturalness or pleasantness; 192 Italian reference words, so one word is 0.5 points and gaps of a few points between the
top voices are within noise (greedy decoding is not bit-reproducible); the sweep feeds raw sentences, without the app's text preparation, so digits, abbreviations and prices also test the
engine's own normalization; RTF was measured on a loaded host (load 7 to 12) and is not a phone figure; the 16 kHz resampling and a single STT model add their own bias. A listening test on the phone may overrule this default.
Rerun: `TtsVoiceSweepKt tools/eval/tts-voice-sentences.tsv <dir>/wav` then `python3 -I tools/eval/tts-voice-pick.py --model build/stt-models/ggml-small-q8_0.bin --clips <dir>/wav`.

### Not done and limits

- Not verified on a phone: microphone capture while dictating, the permission prompt from the composer, the level indicator, exclusion with
  hands-free on the device, the latency of one job with a real model, and a recording interrupted by backgrounding the app.
- The LAN browser path (capture in the page, `POST /v1/audio/transcriptions`) is outside this section.
- Dictation records until stop (or the cap) and transcribes once; it does not stream partial text.
- The language rule is `SpeechLanguage.forModel`, shared by `DictationTranscriber`, `QueuedMicrophoneTranscription` and the HTTP
  transcription route (`TranscriptionRoutes`); `SpeechLanguageChecks` and `TranscriptionRouteChecks` pin it.

### Language stickiness per session (18 Dec 2026; host verified, NOT verified on a phone)

Order of decision for one utterance: an explicit request language, else the master's setting, else the phone locale when the engine
supports it (master only), else detection. Per-utterance detection is unreliable on short clips ("prova" heard as "bravo", Greek or
Portuguese transcripts), so in the last case (unsupported phone locale, or a LAN browser with Automatic) the language is detected
**once per session** and then pinned (`SessionLanguagePin`, pure, `SessionLanguagePinChecks`):

- The first utterance with at least 2 s of audio (`MINIMUM_DETECTION_MS`) and at least 8 characters of transcript is detected;
  its language (a whisper code) is pinned for the rest of the session. 2 s is about five to six spoken words, the length below which
  the misdetections were observed; shorter utterances are still detected but never pinned, so the pin waits for a long one.
- Once pinned, every later utterance of the session, short ones included, is sent with that language. The pin is not replaced
  by later detections.
- An explicit language (request or setting) always wins and clears the pin, so setting Automatic again detects anew. An explicit
  `auto` request detects that one utterance and leaves the pin untouched. English-only models never get a language.
- A session is a dictation conversation (the page's `session` id, renewed when a language setting is saved) or one hands-free run
  (the app creates an id at each real start; the browser renews it at each start). Ids are `[A-Za-z0-9_.-]{1,64}`, keyed per user,
  at most 64 live sessions (least recently used dropped: it only costs one more detection). Without an id nothing is pinned.
- Wire: `dictation.start` takes an optional `session`; `POST /v1/audio/transcriptions` and `POST /api/voice/turn` take an optional
  `session` form field; the in-process hands-free turn passes the run's id. STT still goes through the global queue; the pin is learned
  from the finished transcription and adds no job.


### Voice messages: send at once (host checked, NOT verified on a phone or in a browser)

- Preference: Profile > Personalization, "Send voice messages right away" (default off). Helper text: "Off: the transcript goes
  into the message box so you can edit it first." Stored per user as `sendVoiceMessages` (boolean; absent means off), accepted only
  as true or false by `PersonalProfile.update`. Web: `web/voice-send.js`, read when a transcript arrives.
- Off: the transcript goes into the text box and is never sent (unchanged behaviour).
- On: a completed transcript is appended after any typed text and submitted through the composer's own submit, the same path as
  Send. An empty transcript or a failed transcription sends nothing and shows the existing message. A cancelled recording (trash,
  Escape, phone cancel) never reaches the send. If a chat is still busy, the submit is refused as for Send and the text stays in the box.
- Checks (host): `tools/voice_send_checks.mjs` (both modes, typed text, empty, failed, cancel, mode switched during recording,
  settings wiring) and `PersonalProfileChecks` (boolean flag, owner isolation, invalid values refused).

## Residency: when the speech engine stays in RAM (17 Dec 2026; host verified, NOT verified on a phone)

The whisper model (0.4 to 0.9 GB in RAM) is loaded by the first transcription and unloaded by the policy below. It is never
loaded by selection or by Status.

- **Pin**: a hands-free session (`HandsFreeSession`, through its `speechPin` port; on the phone `VoicePort` takes it) holds one
  pin from listening until stop or failure. Pins are counted: two sessions, two pins; a repeated start holds nothing more; a pin
  handle releases once. While a pin exists the engine is not unloaded.
- **Idle unload**: `SPEECH_IDLE_UNLOAD_MILLIS` = 5 minutes after the last transcription settles, with no pin. Each transcription
  restarts the clock, so a voice-turn burst keeps the engine loaded between turns.
- **Never during work**: `SpeechEngineHolder` counts every transcription from queueing until it settles (done, failed, cancelled
  or never started). The idle timer is disarmed while the count is above zero and the unload happens only when the count and the
  pins are zero. A transcription after an unload loads the model again inside its own queued job, transparently.
- **Injectable scheduler**: `DelayedTasks` (production: one daemon thread, `ThreadDelayedTasks`) makes the timer testable; the
  checks (`SpeechResidencyChecks`) use a manual scheduler and no real sleeps.
- **Web and PC**: there is no hands-free session object on the host. Voice turns from the web page keep the engine loaded only by
  the idle clock (consecutive turns within five minutes); an explicit web session pin is not implemented yet.
- **States** (`SpeechModelState`, Status field `speechModel.state`): `loaded` (in RAM now), `pinned` (pinned, not loaded yet; the
  next voice turn loads it), `on_demand` (unloaded and unpinned: "loaded on demand"), `none` (no model selected).
- **RAM planning** (`SpeechModelMemory.planningReserveBytes`): the main-model verdict subtracts the speech estimate only for a model that
  is not resident yet but will be, the `pinned` state (hands-free holds it; the next voice turn loads it). A `loaded` engine is already
  absent from the measured free RAM, so it is not subtracted again (that double count made every verdict too pessimistic), and
  `on_demand` reserves nothing. The estimate is ESTIMATE, not a measurement. `reservedBytes` is the display figure (Status `residentBytes`).
- **Automatic decision counts the engine once**: while the engine is `loaded` its RAM is already absent from the measured free RAM, so
  `SpeechModelMemory.decision` passes `speechBytes = 0` (`speechLoaded` from `SpeechEngineHolder.residency().loaded`). `pinned` (not
  loaded yet) and `on_demand` count the estimate, as the main model does before it loads.
- **Status fields** (`speechModel`, existing names kept): `activeId`, `activeName`, `multilingual`, `basis`, `measured`, `installed`
  unchanged; `residentBytes` = bytes shown as resident now (estimate when `loaded` or `pinned`, 0 when `on_demand`, null with no selection; display only, planners use `planningReserveBytes`);
  new: `state` (`none` | `on_demand` | `pinned` | `loaded`), `loaded` (boolean), `pins` (count), `idleUnloadSeconds` (300),
  `estimateBytes` (the estimate once loaded, null with no selection).
- **Known limits**: a cancel that lands just as a running job settles can still reach the engine through the stop hook before the
  job's cleanup; the unload only follows five minutes of silence, so this cannot close a live engine in practice. A job expired by
  the scheduler without a cancel callback would keep its count (the model stays loaded; no unload, no leak beyond that).
  `state` reads `on_demand` during a load that has started but not finished.

## Warm-up: the first transcription of a voice flow (21 Dec 2026; host verified, NOT verified on a phone)

Observed on the phone: the first `/v1/audio/transcriptions` call after launch took `whisperMs 3662` (rtf 1.79) for a 2 s clip; steady state is rtf ~0.23.

- **Cause, from the code** (the phone measurement of the split is still to do, see below): the model is loaded lazily by the first queued transcription
  (`SpeechEngineHolder.acquire`, called from the job), and `whisper_full` itself initialises more on its first run: the VAD context is created
  and cached on the first call per state (`native/stt/stt.cpp`: "whisper caches the VAD context per state"), the encoder/decoder state buffers
  are first touched, and the worker threads and CPU clocks start cold. `whisperMs` (`processing_ms`) wraps only `whisper_full`; the model load
  was in neither `whisperMs` nor `queueWaitMs`, so the first voice turn paid load plus the cold run and the log could not tell them apart. A
  host run (small q8_0, 4 threads, no VAD speech) did not reproduce a slow first call: the penalty is device specific.
- **Warm-up** (`SpeechEngineHolder.warm()`, native `nodellm_stt_warm`): loads the engine when it is not resident and runs it once on one
  second of synthetic audio: silence through the real path first (loads and caches the VAD context), then very quiet deterministic noise
  without VAD, in the short-clip window, capped at 4 tokens (encoder, decoder, buffers, threads). Output is discarded.
- **Triggers**: the phone's hands-free session and dictation call it right after taking their pin (`VoicePort`, `PhoneDictation`); a LAN
  browser calls `POST /v1/audio/transcriptions/warm` when dictation or hands-free starts its own capture (`nodeWarm` in
  `web/dictation-transport.js`, fire and forget, at most once per 10 s per page). The app transport never calls it (the phone does it itself).
- **Endpoint**: same authentication and `inference:submit` scope as transcribing (403 `SCOPE_REQUIRED` otherwise, 503 `SPEECH_UNAVAILABLE`
  without a model), empty POST body, answer 202 `{"status": "warming"|"ready"|"skipped"|"throttled"}`; it never waits for the load.
- **Not a job**: it does not enter the global queue and is never visible in job lists. It yields to real work: nothing starts while a
  transcription is queued or running or while `warmAllowed` is false (on the phone: the language model is busy, or the RAM plan does not
  fit the speech engine beside the main model); a transcription queued during a warm-up aborts it (`SpeechToText.cancel`) so it never holds
  the engine's run slot in front of a user job. One warm-up at a time, idempotent while the engine stays loaded (`ready`), and at most one
  start per `SPEECH_WARM_MIN_INTERVAL_MILLIS` (10 s) whoever asks, so a client cannot make the node reload the model in a loop.
- **Release**: after a warm-up without a pin the usual idle timer (5 minutes, or the residency decision) applies. `SpeechEngineHolder.trim()`
  (Android `onTrimMemory`: running low or critical, or background levels) unloads an engine nothing uses, even when the residency decision
  would keep it; a pin, a queued or running transcription keeps it, and a running warm-up is aborted instead.
- **Logs** (tag `NodeLLM.Speech`): `stt model loaded loadMs=..`, `stt warm-up done|cancelled loadMs=.. warmMs=..`, `stt warm-up skipped ..`,
  `stt warm-up failed: ..`, and every job line now carries `loadMs` (0 when the engine was resident) next to `whisperMs`.
- **Checks**: `SpeechWarmupChecks` (idempotent, not a queue job, skipped while busy, abort by a queued transcription, veto and throttle,
  idle release, trim rules, failure isolation, loadMs in the trace), `TranscriptionRouteChecks` (401/403/405/202/503 of the endpoint),
  `tools/dictation_checks.mjs` and `tools/speech_language_checks.mjs` (page-side hint and its rate limit). To do on the phone: read the first
  job line after launch with and without a warm-up (`loadMs`, `whisperMs`, rtf), and the warm-up's own `warmMs`; the benefit is not measurable on the phone so far: see "Warm-up on the phone (21 Dec 2026)" below.

## Verification

Verified on host (x86-64, AMD Ryzen 5 3600X, Linux, CPU only):

- `libnodellm-stt` builds for host and for Android arm64 (NDK 30); exported symbols are only the JNI functions and
  the `nodellm_stt_*` API.
- `SpeechToTextChecks` (in `tools/kotlin-checks.txt`, serial list): PCM helpers and thread cap; with the library and
  `build/stt-models/ggml-tiny.bin` present it transcribes `test-fixtures/speech/jfk.wav` (public-domain excerpt, see
  its README), checks the words, detected language `en`, determinism, cancellation (stops in about 0.4 s and the engine
  works afterwards) and the error paths. It prints `SKIP` when the library or model is missing, so CI without
  downloads still passes.
- Fetch the model for the check: Hugging Face `ggerganov/whisper.cpp` revision
  `5359861c739e955e79d9a303bcbc70fb988958b1`, file `ggml-tiny.bin`, SHA-256
  `be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21`, into `build/stt-models/` (not tracked).

Not verified: anything on a phone (loading the Android library, speed, memory, thermal behavior), accuracy beyond one
English sample, languages other than English, models larger than tiny, the queue integration, the HTTP endpoint, TTS,
VAD, hands-free, and the APK packaging of `libnodellm-stt.so` (the Android `.so` is built and checked for exports only;
it is 14 MB unstripped, as other native libraries before release stripping).

## Phase 2: platform voices (read aloud, no models)

Status (17 Dec 2026): compiled and host-checked; not verified on the phone (Italian voice availability on the device,
WebView port delivery, TextToSpeech output). See the status note.

- Text: `web/speech-text.js` turns a finished answer into speakable prose (code, inline code, URLs, LaTeX, tables,
  images and markup are dropped, words are kept) and cuts it into sentences (abbreviations, decimals, initials,
  Italian and English punctuation, newlines). It also guesses the language (it, en, es, fr, de, pt, ja, zh, ru, ar) from
  common words; an unclear text gets the device's default voice.
- Output, one interface (`isAvailable`, `voices(lang)`, `speak(sentence, lang, onEnd)`, `cancel`) with two adapters in
  `web/speech-output.js`: `window.speechSynthesis` (PC and LAN pages) and the app. The app adapter talks through a
  WebMessagePort that the native app posts only to `https://nodellm.local`, the same pattern as the master channel. No
  `addJavascriptInterface` is used: a JavaScript object would also be reachable from other frames.
- Native: `android/.../SpeechPort.kt` (protocol, validation: language tag pattern, 1000-character text cap, 4 KiB message
  cap) and `SpeechEngine.kt` (`android.speech.tts.TextToSpeech`, `QUEUE_ADD`, `stop()` on cancel, `shutdown()` on
  activity destroy, `isLanguageAvailable` for the voice check). `AndroidManifest` lists `TTS_SERVICE` in `<queries>`.
- Controller: `web/speech-reader.js` owns the queue. "Read aloud" in the message menu cancels what is queued, then
  queues the answer. A normal chat never reads by itself (the earlier auto-read preference was removed on 21 Dec 2026; the model speaks only in hands-free
  mode). Chats that are opened never replay old answers.
- Player (web/speech-reader.js, `#speech-player`): the message menu has one entry, "Read aloud", which becomes "Stop reading" for the
  message being read; reading another message stops the current one (one reader at a time). While reading, a compact pill above the
  composer shows "Preparing voice..." until the first sentence is accepted, then "Reading aloud" with a Stop button; the message being
  read carries a left accent marker. Only the visible answer is read; code, formulas and tables are skipped silently and the pill says so.
  An error (no voice, busy node, refused text) is shown once in the pill in plain language until dismissed, never as a repeated toast.
  The pill is a polite live region; Stop and Dismiss are real buttons (touch target, keyboard reachable).
- Stop rules: a new message, the Stop response button, edit/regenerate/delete of a message, a chat switch (open, new chat, delete),
  starting hands-free or dictation, the page becoming hidden, and sign-out end the queue at once. Host-checked only
  (`tools/speech_reader_checks.mjs`); the look on the phone is not verified yet.
- Missing voice: if the device or browser has no voice for the detected language, nothing is spoken in another voice;
  the notice names the missing language. If the phone's engine refuses a sentence in the middle of an answer, the sentences already
  queued for that answer are stopped and the problem is reported (`AndroidSpeaker.abandon`).
- No read-aloud preference exists any more (see above); the voice choice and the speech language stay in Profile > Personalization.

Verified on host: `tools/speech_text_checks.mjs`, `tools/speech_output_checks.mjs`, `tools/speech_reader_checks.mjs`
(fake speech engines and a fake port). Not verified: real voices on the phone, Italian voice installed or not, the port
delivery in the WebView, speech continuing while the screen is off, and the browser voices on PC.

## Voice choice and residency mode (17 Dec 2026; host verified, NOT verified on a phone)

Owner request: let each user pick the read-aloud voice, and let the master keep the speech models resident when RAM allows.

- **Voice list** (protocol additions on `nodellm:speech-port`): `{"kind":"voiceList","id":n}` replies `{"ok":true,"voices":[{id,name,lang,quality,requiresNetwork:false}]}`.
  On the phone the list is the device's `TextToSpeech` voices with `isNetworkConnectionRequired` false; the phone sends it through
  `SpeechVoices.parse` (`gateway/.../SpeechVoices.kt`), so malformed entries, duplicates and network voices are dropped and the list
  is capped at 200. `{"kind":"prefer","id":n,"voice":"<id or empty>"}` stores the app voice on the phone (`SpeechVoiceChoice`); the
  native hands-free speaker and the page read-aloud both use it. Speak messages are unchanged.
- **Browser**: `speechSynthesis.getVoices()`, id = `voiceURI`; voices with `localService: false` are excluded (they need a network), so
  a browser may list fewer voices than it offers. `web/speech-output.js` `voiceList()`.
- **Preference**: stored in the user's profile as `speechVoiceApp` and `speechVoiceBrowser` (the id, or `""` for "Automatic (match the
  answer's language)", the default). Validation: at most 200 characters, no control characters (`PersonalProfile`). Per user and per
  platform kind; a sign-out resets the page's copy.
- **Fallback**: a saved voice that the device no longer lists plays with the automatic language voice, and the page shows one notice per
  kind (`takeFallbackNotice`, `web/speech-voice.js`) until the user saves a new choice. The phone's own fallback is the same rule (an
  unknown name uses the language voice). Hands-free in the browser speaks with the saved voice through `currentOutput()`; the
  fallback notice itself appears in read-aloud and in Profile > Personalization, not in the hands-free status line.
- **Page**: Profile > Personalization > "Voice" (select, labelled "Voice on this phone" in the app, "Voice in this browser" in a browser).

### Residency mode

- **Setting** (master, Administration > Inference device > Speech models): `automatic` (default), `always`, `on_demand`. Stored in the
  node preferences (`speech-residency`), set by `PUT /api/admin/speech-residency {"mode"}`; master only.
- **Decision** (`SpeechResidencyPolicy`, pure, `gateway/.../SpeechResidencyPolicy.kt`): `left = availableRam - mainModelBytes - speechEstimate
  - RUNTIME_MARGIN_BYTES` (512 MB, the planner's existing safety margin). `fits` is `left >= 0`. `mainModelBytes` is the main model's
  weights file size while it is not loaded yet, and 0 once it is loaded (its memory is already out of the measured free RAM). The
  speech estimate is ESTIMATE (`SpeechMemory`), not a measurement.
  - `automatic`: keep loaded when it fits; otherwise the idle unload (5 minutes) applies.
  - `always`: keep loaded whatever the plan says; the reason says "would leave less than the safety margin, kept loaded anyway".
  - `on_demand`: the idle unload, as before.
  - No speech model selected, or unknown free RAM: not kept (`always` still keeps when RAM is unknown).
- **Where it acts**: `SpeechEngineHolder(keepLoaded = ...)` reads the decision when the idle timer would be armed, so a kept model is never
  unloaded by the timer; the decision is re-read at each arm, so a RAM change applies from the next transcription. There is no preload:
  the model still loads on its first use. Hands-free pins and the queue rules are unchanged.
- **Status** (`speechModel`): new `residencyMode` (`automatic` | `always` | `on_demand`) and `residencyDecision` `{keepLoaded, fits,
  marginLeftBytes, reason}`. The reason is a short string, for example `Automatic: fits with 1.4 GB margin` or `Automatic: would leave
  less than the safety margin, unloaded after 5 minutes idle`. `web/status-hardware.js` shows the state (`Loaded`, `Pinned by hands-free`,
  `On demand`, `No model selected`) with the mode and the reason.

### Not done

- A read-only line showing the active STT model to non-master users (Profile/Status). `/api/status` is native-only and Status resources
  are master-only by the current contract; a new read endpoint is needed and is not built.
- Real RAM figures and the loaded STT memory on the phone: only host checks exist. Measure the main-model and STT footprint on the phone
  before trusting the "fits" verdict.

### Checks (host)

- `gateway` `SpeechVoicesChecks` (list parse, validation, cap, network exclusion, preference fallback, wire round trip, profile keys)
  and `SpeechResidencyPolicyChecks` (modes, margin boundary, main model reserve, unknown RAM, no speech model); `SpeechResidencyChecks`
  adds keep-loaded cases (no idle unload; decision re-read at each arm).
- `tools/speech_voice_checks.mjs` (list parse, per-kind preference, one-time fallback notice, browser and app adapters, Status residency
  line); `speech_output_checks.mjs` and `speech_reader_checks.mjs` still pass.

## Quality levers: VAD, decoding, language, hallucination filter, WER tool (17 Dec 2026; host verified, NOT verified on a phone)

Goal: better transcripts from the same pinned engine, without denoising (research: denoising raised WER) and without any
unmeasured claim. Values below are named defaults, not measured optima; the WER protocol decides any change.

### Pins and files

- whisper.cpp v1.9.6, unchanged (`tools/ci/pins.env`).
- Silero VAD model `ggml-silero-v6.2.0.bin` from Hugging Face `ggml-org/whisper-vad`, revision
  `9ffd54a1e1ee413ddf265af9913beaf518d1639b`, 885098 bytes, SHA-256 `2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987`
  (the LFS hash of the file at that revision). Pinned as `SILERO_VAD_*` in `tools/ci/pins.env`; fetched and checked by
  `tools/fetch-stt-vad.py` into `build/stt-models/` (stdlib only; temporary file, size and SHA-256 checked, then renamed).
  License: MIT (the ggml conversion repository is tagged MIT; the upstream model is `snakers4/silero-vad`, MIT, text in
  `web/licenses/silero-vad.txt`, listed in `THIRD_PARTY_NOTICES.md` and `web/license-notices.js`, served by `WebAssets`).
- Android: packaged in the APK as an asset, not committed to the repository. `tools/build-native.sh` runs
  `tools/fetch-stt-vad.py --out build/android-assets/stt`, which downloads the pinned file (or keeps a copy that already
  matches), checks size and SHA-256, and writes `silero-vad.properties` (file, size, sha256) next to it. `build.gradle.kts`
  adds `build/android-assets` to the asset folders, so the APK holds `stt/ggml-silero-v6.2.0.bin` and `stt/silero-vad.properties`.
  `build/` is git-ignored, so neither file is committed.
- Phone runtime (`AndroidSpeechVad`, `SpeechVadInstall` in the gateway): the first load copies the asset once to app-private
  storage (`files/stt/`) through a temporary file, checks size and SHA-256 against the pin, then renames it into place. A
  later load keeps the file when it still matches. A missing or failing asset turns VAD off for that load, speech still
  works, and Status reports `speechToText.vad` as `off` (the master also sees `vadReason`; clients never see a path).

### Native API (`native/stt`, additive, C and JNI)

- `nodellm_stt_configure(handle, nodellm_stt_options*)`: beam size, VAD model path (empty = off), VAD threshold, minimum
  speech, minimum silence, padding and maximum speech length. Called once on a fresh handle; it refuses after the first
  transcription (whisper caches the VAD context per state) and checks that the VAD file can be read.
- VAD runs inside `whisper_full` (`params.vad`, `params.vad_model_path`, `params.vad_params`). When VAD finds no speech,
  whisper returns 0 with zero segments; the text is then empty and the voice turn reports `NO_SPEECH` as before.
- `nodellm_stt_result` now carries the segments (text and no-speech probability) instead of only the joined text.
  JNI `nativeTranscribe` returns `[language, audioMs, processingMs, segmentCount, audioCtx, (noSpeech in millionths as String, text as
  UTF-8 byte[])*]`: the probability is an integer so the text does not depend on the process locale (a float string broke the
  first host run). Segment text travels as raw bytes and is decoded in Kotlin (`decodeSegmentTexts`, `WhisperRuntime.kt`): a
  code point split between two segments is carried into the next one, malformed or truncated bytes become U+FFFD.

### Settings (`gateway/.../SpeechTuning.kt`, named constants)

| Setting | Default | Why |
| --- | --- | --- |
| Decoding | greedy (`GREEDY_BEAM = 1`); whisper's temperature fallback stays on | whisper.cpp default; beam 5 (`CANDIDATE_BEAM`) is the A/B candidate only |
| VAD threshold | 0.5 | Silero recommendation |
| VAD minimum speech | 250 ms | drops clicks; whisper default |
| VAD minimum silence | 300 ms | whisper default 100 ms splits sentences at short pauses |
| VAD speech padding | 200 ms | whisper default 30 ms clipped word onsets and offsets |
| VAD maximum speech | 28 s | keeps each segment inside whisper's 30 s window (the phone's segmenter already caps at 20 s) |
| Encoder window (`SpeechEncoderWindow`) | dynamic for clips up to 12 s: `ceil(seconds * 50) + 100` positions, at least 256, at most 1500; temperature fallback kept | host-measured, see "Short utterances"; `SpeechEncoderWindow.FULL` is the unchanged 1500-position path |

`SpeechDecoding(vadModelPath = null)` turns VAD off explicitly (for ablations). Every platform builds its engine factory with
`whisperSpeechFactory(source)`, where `source` is a `SpeechVadSource` (`probe` for Status, `resolve` before each load):
the host (`HostSpeech`, file read in place from `build/stt-models/`) and the phone (`AndroidSpeechVad`, from the APK asset).
The default constructor of `WhisperSpeechToText` still has VAD off; only the platform factories turn it on.

### Language

- Preference: Profile > Personalization, "Speech language" (English UI): Automatic (default) | Italiano | English | Français |
  Deutsch | Español | Português. Stored in the user's profile as `speechLanguage` with the whisper codes `""`, `it`, `en`, `fr`, `de`,
  `es`, `pt` (`SpeechLanguage.codes`, validated in `PersonalProfile.update`; anything else is refused and nothing is saved).
  It is per user, never shared between users, and grants no permission.
- Hands-free (web page and phone): the page sends the preference with each turn (`language`) and with `handsfree.start`. The
  preference is read again at each hands-free start, so a change made in Profile applies to the next session. Automatic sends
  no language.
- API `POST /v1/audio/transcriptions`: when the request omits `language` (or leaves it blank), the caller's own profile
  preference applies; `auto` and an explicit code are used as sent. Only the caller's own profile is read, and only for this
  endpoint: the voice turn `POST /api/voice/turn` and the other endpoints are unchanged. The rule is `SpeechLanguage.forModel`,
  the same one microphone_transcribe and dictation use: an English-only active model receives no language (the wire format
  is still validated first: two or three letters, or `auto`; a regional tag such as `it-IT` is refused with 400).
- The transcription language is the value sent for the request; absent, the engine detects it.

### Hallucination filter (`SpeechTextFilter.kt`, pure, host-checked)

1. Stock phrases (the normalized list in `SpeechTextFilter.HALLUCINATIONS`: Italian "Sottotitoli creati dalla comunità
   Amara.org", "Sottotitoli a cura di QTSS", "Grazie per la visione"; English "Subtitles by the Amara.org community",
   "Thank you for watching", "Thanks for watching") are dropped when the phrase is the whole utterance, or when its
   segment has a no-speech probability of at least 0.6 (`NO_SPEECH_DROP`, whisper's own threshold). Interpretation: the
   brief said "low no-speech confidence"; the rule drops the phrase where the model is least sure there is speech. A phrase
   inside a segment the model believes is speech is kept, so ordinary "thank you" speech is not removed.
2. Repetition loops: a word sequence of 1 to 8 words repeated more than 3 times in a row is cut to 3 copies. Only the dropped words are
   removed: the spaces and line breaks around the kept words are kept as the engine wrote them.

### Host measurements (17 Dec 2026, ggml-tiny, CPU, one run each, no warm-up statistics, host not controlled)

- `jfk.wav` (11 s), greedy, VAD on: "And so my fellow Americans ask not what your country can do for you, ask what you can do
  for your country." Against the reference with punctuation removed: WER 0.00% (22 words). Processing 711 ms (RTF 0.065).
- Padded jfk (1 s silence on each side), VAD on: same words, none clipped.
- 5 s of digital silence, VAD on: "" in 28 ms. VAD off (same engine): "[BLANK_AUDIO]".
- 5 s of uniform noise at amplitude 0.05, VAD on: "" in 28 ms. VAD off: not measured.
- Not measured: WER on any speech set beyond jfk, q5_0/q8_0/f16 ablations, beam 5, forced versus automatic language, latency
  P50/P90/P99, memory, and anything on the phone.

### WER tool and protocol (`tools/stt_wer_eval.py`, stdlib only)

- `python3 -I tools/stt_wer_eval.py --selfcheck` (in `tools/check.sh`) checks the Levenshtein S/D/I counts, normalization,
  Italian and English number spelling, and the hallucination rate.
- Use: `--manifest manifest.json --hypotheses hyp.json [--lang it|en] [--json]`. Manifest items `{id, wav, kind, reference}`
  with `kind` speech, silence or noise (silence and noise use an empty reference). Hypotheses `{id: text}` or `[{id, text}]`.
- Normalization (both sides alike): NFKC, lowercase, apostrophes (straight and typographic) become spaces, other punctuation
  becomes spaces, integers 0-99 are spelled out in the chosen language. Larger numbers stay digits on both sides.
- Reports WER, CER over normalized characters, S/D/I counts, and the share of silence or noise clips with any text after
  normalization.
- Test set to build (not yet recorded): speech clips in Italian and English, read and spontaneous, with human references;
  5 to 10 s of room tone and typing or street noise at 0 to 20 dB SNR, referenced as empty. Hypotheses are produced by the
  same engine and the same settings for each arm.
- Arms: model quantization q5_0, q8_0, f16 (same model family); decoding greedy versus beam 5; language forced versus
  automatic; VAD on versus off. Each arm reports WER, CER, hallucination rate and real-time factor. A change of a default
  needs the arm result in this section. The hypothesis harness for the phone is not written yet.

### Short utterances: dynamic encoder window (21 Dec 2026; HOST-MEASURED on x86-64, phone speed NOT measured)

Whisper encodes 1500 positions of 20 ms (a 30 s window) however short the clip, so a 3 s utterance pays for 30 s of encoder work. For a clip of
at most `SHORT_CLIP_MAX_SECONDS` (12 s) the engine now sizes the window to the clip and decodes it as one text segment:

- `audio_ctx = clamp(ceil(seconds * 50) + margin, minCtx, 1500)` (`native/stt/audio_ctx.h`; mirrored by `SpeechEncoderWindow.dynamicPositions`),
  margin 100 and floor 256 by default; `seconds` is the clip handed to the engine (the phone's segmenter output, padding included). The internal
  Silero VAD only removes audio from it, so the window is an upper bound and never cuts speech.
- On the same clips: `no_timestamps`, `single_segment`, a token budget of `16 * seconds + 24`, greedy decoding, temperature fallback kept
  (`short_clip_fallback`; with it off the cut window loops on the last words), language as set by the app.
- Repetition guard (`native/stt/repetition.h`): a cut window can make the decoder repeat the end of the sentence ("Buongiorno. Buongiorno.", a whole
  phrase three times). When the fast result shows a loop signature (a block of words three or more times in a row, or a block of three or more words twice in a row up to the end of the text), the clip is decoded again with the full 1500 window and default
  decoding, and that result is used (`result.audio_ctx` then reports 1500). A short legitimate repeat ("ciao ciao", "no no", "uno due uno due") is not flagged, so it costs no extra decode.
- Clips longer than 12 s, `SpeechEncoderWindow.FULL` (`dynamic = false`) and every other path keep the full window. `fixedPositions` forces one window
  for every clip and exists for the evaluation only (no guard, no retry).
- API: `nodellm_stt_options` gained `dynamic_audio_ctx`, `audio_ctx_margin`, `audio_ctx_min`, `short_clip_max_s`, `short_clip_fallback`,
  `fixed_audio_ctx`; Kotlin `SpeechDecoding.window: SpeechEncoderWindow` (defaults in `SpeechTuning`). Nothing in the user interface changes.

Method (`tools/eval/stt-short-eval.py`, library `build/stt-host/libnodellm-stt.so` through ctypes, 4 threads, Silero VAD and decoding as in the app,
language forced to `it`). Corpus: 36 Italian sentences of 1 to 10 s (`SttEvalCorpus.kt`), read by the app's Supertonic 3 voice with three voice and speed
pairs (voice 0 at 1.0, voice 3 at 0.9, voice 6 at 1.1), resampled to 16 kHz, 0.3 s of room noise before and after, white noise at 24 to 30 dB SNR. The reference is
the sentence that was synthesized. Corpus B is the same sentences with the voices rotated and another noise seed (confirmation). Metrics: WER and CER after the
normalization of `tools/stt_wer_eval.py`; time is `whisper_full` wall time, best of two runs after a warm-up, on a shared host (load average 3 to 20): a
relative hint, not a phone number. Clip `it02` ("Grazie mille." synthesized as 8.2 s of babble, a TTS failure) is excluded from every aggregate by a fixed
plausibility rule; the remaining 35 clips hold 332 reference words, so one word is 0.3 WER points. Greedy decoding with temperature fallback is not
bit-reproducible: the same baseline gave WER 3.92 in one run and 4.52 in another.

Model: `ggml-small-q8_0.bin` (252 MiB, the file the phone uses, sha256 `49c8fb02b65e6049d5fa6c04f81f53b867b5ec9540406812c643f177317f779f`, from `ggerganov/whisper.cpp`).

Window sweep on corpus A, small q8_0, the engine as it was before the repetition guard (fixed windows are never guarded; "dyn" = dynamic, "fb" = fallback kept):

| Setting | WER % | CER % | median ms | mean ms | catastrophic clips |
| --- | --- | --- | --- | --- | --- |
| full 1500 (baseline) | 3.92 | 1.10 | 2567 | 2523 | - |
| fixed 1000 | 3.31 | 1.10 | 1566 | 1554 | - |
| fixed 768 | 3.31 | 1.10 | 1217 | 1206 | - |
| fixed 512 | 4.22 | 1.42 | 973 | 1726 | - |
| fixed 384 | 4.22 | 1.42 | 659 | 661 | - (the 25 s recording falls apart: CER 0.59 to 0.71 against the full window) |
| fixed 256 | 51.81 | 43.74 | 499 | 2965 | 8 (clips above 5 s are cut) |
| full window, fast decoding only | 3.61 | 0.89 | 2408 | 2371 | - |
| dyn margin 100, floor 256, fb | 4.22 | 1.26 | 646 | 797 | - |
| dyn margin 64, floor 128, fb | 4.82 | 2.79 | 579 | 732 | 2 (repeats of 1-word sentences) |
| dyn margin 32, floor 64, fb | 13.86 | 11.57 | 549 | 827 | 2 |
| dyn margin 64, floor 128, no fallback | 51.81 | 41.64 | 582 | 629 | 3 (loops) |
| dyn margin 16, floor 32, no fallback | 137.95 | 145.79 | 546 | 690 | 5 |

Final engine (with the repetition guard and the token budget), small q8_0, `dyn` rows, fallback kept unless stated:

| Setting | Corpus A WER / CER / median / mean ms | Corpus B WER / CER / median / mean ms |
| --- | --- | --- |
| full 1500 (baseline) | 4.52 / 1.58 / 2423 / 2384 | 2.41 / 0.74 / 2420 / 2377 |
| margin 100, floor 256 (default) | 5.12 / 1.89 / 603 / 646 | 2.71 / 0.89 / 608 / 645 |
| margin 64, floor 128 | 5.12 / 1.89 / 583 / 788 | 3.31 / 1.00 / 615 / 750 |
| margin 64, floor 128, no fallback | 5.12 / 1.89 / 588 / 737 | 3.31 / 1.00 / 608 / 729 |
| margin 32, floor 64 | 5.12 / 1.89 / 671 / 963 | - |
| margin 16, floor 32, no fallback | 5.12 / 1.95 / 554 / 871 | - |

Tiny (`ggml-tiny.bin`, corpus A, final engine): baseline WER 21.99, margin 100 floor 256 WER 19.88 at median 182 ms against 331 ms. Before the guard the same
setting reached WER 91.87 (every other clip looped); tiny is the model that proved the guard necessary.

Decision: default margin 100, floor 256, up to 12 s, fallback kept, repetition guard on. It is within +0.6 (A) and +0.3 (B) WER points of the baseline
(limit was +1.0), has no clip with CER above 0.5 that the baseline got right, and is the fastest by mean time because it retries least (none of the 35 clips went back to
the full window on either corpus; margin 64 retried 2, margins 32 and 16 retried 4 to 5): median 603 ms against 2423 ms (4.0x faster), mean 646 against 2384 ms (3.7x). Smaller windows are not faster
once retries are counted and without the guard they fail. The 25 s real recording (above 12 s) takes the unchanged full path and matches the baseline
exactly; the 10 s real recording (`it-ref-10s-24k.wav`, fast path) differs from the full-window text by CER 0.057. Fixed 768 and 1000 positions also held
quality on this set but cannot adapt to the clip, and every fixed window below 7.7 s hurts longer speech, so they are not a default.

Limits: synthetic speech (one TTS engine, three voices) plus noise, not human recordings (only two public-domain readings of one speaker, no reference text);
one language; 35 clips per corpus; host CPU, not the phone; WER differences below about 1 point are noise. Not measured: base and medium models,
q5_0, `flash_attn`, beam 5 on the short path, human spontaneous speech, any phone latency. The expected 3.7x to 4x is the host encoder ratio; the phone
number must be measured with the `NodeLLM.Speech` log line (`whisperMs`, `rtf`) before and after, with `SpeechEncoderWindow.FULL` as the control.
Raw tables: `build/stt-eval-20261221/` (`README.md`, `summary-*.tsv`, `clips-*.tsv`).

Checks: `native/stt/audio_ctx_test.cpp` and `native/stt/repetition_test.cpp` (pure, run by `tools/build-stt.sh host`); `SpeechToTextChecks`
(formula cases mirrored in Kotlin, and a host smoke that the default window decodes the JFK fixture with 675 positions, keeps the words, falls
back to 1500 above the short-clip limit and honours a fixed window).

### Not done and limits

- Android: the VAD model is packaged (see "Pins and files"); the phone runs with VAD on when the asset is present. The native
  library `build/native-libs/arm64-v8a/libnodellm-stt.so` was rebuilt on 17 Dec 2026 with `tools/build-stt.sh android`, and the
  host library with `tools/build-stt.sh host`. Neither has been run on a phone.
- Engine lifetime: `WhisperRuntime` holds its native handle in `NativeHandleGuard` (shared for each call, exclusive for
  load and close). Close interrupts an in-flight transcription and then waits for it, so the handle is never freed under a
  call. `SpeechEngineHolder` refuses `acquire` after `close` and closes an engine that a load finishes after close.
- No phone or device run. WER on a synthetic Italian set is in "Short utterances" (host only).

### Checks (host)

`SpeechTextFilterChecks` (filter rules, repetition cut, settings), `SpeechToTextChecks` (jfk with VAD, silence, noise, padded
speech, VAD-off comparison; prints SKIP for VAD when the model file is missing). The 24 speech-related checks in
`tools/kotlin-checks.txt` passed on the host (`flock build/.agent-check.lock`). Build: `tools/build-stt.sh host`.
- Added 17 Dec 2026: `SpeechVadChecks` (pin parsing, install once with size and SHA-256 checks, a copy that fails the pin is
  never installed, missing or unreadable asset falls back to VAD off, status shows `on`/`off` without paths),
  `PersonalProfileChecks` (speech language: closed set, Automatic stored as empty, per-owner persistence, invalid values refused
  with nothing saved), `TranscriptionRouteChecks` (profile language used only when the request omits `language`; explicit
  values and `auto` unchanged; another user unaffected). `FakeSpeech` records the language of each call.
- Not run: the factory itself (it needs the native library loaded), a phone run of VAD, and any WER result.
- Added with the review fixes: `SpeechTextDecodeChecks` (emoji, accents, split code points across segments, truncated and stray
  bytes) and `SpeechEngineLifetimeChecks` (guard use, replace, close waiting for an in-flight call, closed holder refusing and
  closing late engines). Fakes only, no sleeps: a wait for a blocked close polls the lock's queue state.


### Microphone route selection (dictation and hands-free)

`AndroidAudioCapture` picks the input with `MicrophoneRouteSelector` over the order in `CaptureRoutePlan` (gateway, host-checked): VOICE_COMMUNICATION at the
device native rate, VOICE_COMMUNICATION at 16 kHz, VOICE_RECOGNITION at 16 kHz (no resampling), VOICE_RECOGNITION at the native rate, then MIC at the native rate
(RAW: UNPROCESSED or MIC at native, 16 kHz, then MIC). Some drivers accept a stream, report "recording" and return zero buffers, so a route is accepted only when
its probe shows sustained signal (at least 100 ms of samples with at least 16 non-zero and a peak of 2 or more; silent for 600 ms, or 3 s for the route that worked last (a noise-gated microphone starts with exact zeros), or no data for 1.5 s: released and the next is tried; a stop while probing is its own `Stopped` result and changes nothing; a permission refusal propagates and a read exception closes the AudioRecord). Each probe is logged
(`NodeLLM Microphone route <source>@<rate>: frames=.. peak=.. accepted|skipped (reason)`). Everything read while probing (leading zeros included) is handed on
to the session, so no onset is dropped. The accepted route is stored per capture kind in `files/microphone-route.json` (`MicrophoneRouteCache`, atomic write,
tied to `Build.FINGERPRINT`: an OS update probes again) and tried first by every capture path (dictation, hands-free, microphone tools); it is still probed, and forgotten when
it turns silent or gives no data, or when a session ends MIC_MUTED or a microphone tool records only zeros. A stored route that is not the best-ranked in the plan (a degraded choice after a transient failure) is trusted for 9 starts or 24 h, then the plan is probed again so the echo-controlled route is regained; a best-ranked route is never re-probed and nothing is written when nothing changed. When every route is digitally silent the first one is kept so the session's own silence rule reports MIC_MUTED.

Languages are validated against `SpeechLanguage.codes` plus `auto` before anything is queued: HTTP routes answer 400 `INVALID_LANGUAGE`; dictation, hands-free and
`microphone_transcribe` refuse the tag. A 503 for unavailable speech keeps `code: SPEECH_UNAVAILABLE` and adds `speechCode` (`NO_MODEL`, `ENGINE_UNAVAILABLE`, `STARTING`).

### Resampling (`PcmDownsampler`)

`Pcm.resample` (the engine's input conversion) downsamples through the same filter (`PcmDownsampler.feed(FloatArray)` plus `finish()`, so the length is kept); upsampling stays linear.
The page's `createResampler` (`web/voice-audio.js`) is the same polyphase Kaiser low-pass with a shorter design (passband 45 %, stopband 55 % of the output rate, 60 dB), so it
adds a delay of a few output samples (at 48 kHz about 18 samples, 1 ms) and no longer aliases a 12 kHz tone; its earlier block-boundary bug (a wrong position when the step
passed the end of a block) is fixed (`tools/voice_audio_checks.mjs`).

A native rate other than 16 kHz is converted by a Kaiser-windowed sinc FIR low-pass (passband to 7.2 kHz, stopband from 8.8 kHz, window designed for 70 dB), evaluated
polyphase on the reduced rational ratio (48 kHz: 1 phase, step 3; 44.1 kHz: 160 phases, step 441; more than 1024 phases is rounded to a 1024-phase grid). It is
streaming and zero-phase; chunking does not change the output. The earlier box (area-average) filter left energy above 8 kHz aliased into the speech band.
Host checks (`PcmDownsamplerChecks`): 1 kHz loses under 0.5 dB, 12/18/23 kHz are attenuated at least 50 dB from 48 and 44.1 kHz, chunked output equals one-shot output.
Not measured: recognition accuracy before and after on a phone.

- Dictation in the LAN page: the transcription POST is aborted after 90 s (`TIMEOUT`, "The transcription took too long. Try again.") and the trash button or Escape abandons it while transcribing (the request is aborted, the late transcript is never inserted); the microphone button stays disabled meanwhile (`tools/dictation_checks.mjs`).
- Node voice in the LAN page: a sentence waiting for the capabilities read is dropped by a cancel that came meanwhile; a clip that never reports its end is released after its duration plus 5 s (20 s until the duration is known).

### Capture robustness (host verified where noted; Android COMPILED only)

- `UtteranceSegmenter`: the silence counter is reset when speech is split at 20 s and the cut is clamped (a speech that ended within 0.6 s before the split used to throw and kill the capture); `UtteranceSegmenterChecks`.
- Hands-free ends as muted only after 20 s of exact zeros (it was 4 s; also 20 s before any signal), because a noise-gated microphone returns exact zeros between words.
- `AndroidAudioCapture` ends the session with a message on any `Throwable` from the driver, a watchdog ends it when no samples arrive for 3 s ("The microphone stopped delivering audio."), and a stop that cannot join the capture thread releases the `AudioRecord` and forgets the thread, so the next start is not refused as "already capturing".
- `VoicePort` and `PhoneDictation` run stop and cancel on their own thread: a start (which can block up to 12 s probing routes) no longer delays them; a start queued before a stop is dropped when it runs.

### Language per job and diagnostics

- Effective language: an explicit request tag, else `auto` (detect), else the caller's profile; with the profile on Automatic the master's own jobs (hands-free,
  dictation, microphone_transcribe, in-app voice turn) use the phone's language (`Locale`) when whisper supports it (`SpeechLanguage.preferred(profile, phoneDefault)`);
  other clients' Automatic stays detection. Cause of the "Greek / Portuguese" transcripts: Automatic sent no language and whisper detected per short utterance.
  The in-process voice turn and `POST /api/voice/turn` now use `SpeechLanguage.forModel` like the other routes. English-only models never get a language. No initial prompt is used.
  Not done: a session-sticky detected language when the phone language is unsupported.
- Each finished STT job logs one line under tag `NodeLLM.Speech`: `stt queueWaitMs=.. loadMs=.. audioS=.. whisperMs=.. rtf=.. threads=.. language=<asked|auto> detected=<code>`.
- Threads: `SpeechThreads.plan(setting, performanceCores)`: the `speechThreads` preference (0 = automatic) up to 4, else the performance cores of the CPU topology
  (lowest-clock cluster excluded, as for the LLM) at most 4. There is no UI for `speechThreads` yet. Speech-to-text speed per thread count: not measured (the voice synthesis threads are measured, see "Measured on the phone").
- Queue order: a speech job is a global-queue job; a master job passes every waiting client job but does not interrupt a running generation (no preemption exists), so
  an STT job waits for the LLM generation in progress. Unchanged.

### No voice engine

If the platform has no text-to-speech engine and no app voice is active, `AndroidSpeaker.unavailableReason` is `Speaker.NO_VOICE` ("No voice model is active. Install one in Models."): hands-free announces it when
listening starts (`voiceAvailable=false`) and when an answer cannot be read, and the speech settings show it when the phone lists no voice. No neural TTS exists yet.

## Text-to-speech: in-app neural voice (18 Dec 2026; host verified, Android COMPILED, NOT verified on a phone)

Decision and rationale: `docs/tts-plan.md`. Implemented here: the engine port, the queue job, the model package, the download and the HTTP route
(phases 1 and 2 of the plan). Wired since: the hands-free `Speaker` (phone) and the node voice for LAN pages (see "Node voice in the LAN page").

- Engine: sherpa-onnx C API plus ONNX Runtime in `libnodellm-speech` (`native/speech-onnx`, built by `tools/build-speech-onnx.sh host|android`; the Android
  build also copies the stripped library to `build/native-libs/arm64-v8a`, and `tools/build-native.sh` calls it). First-party layer: `tts-engine.{h,c}`
  (create, synthesize with a chunk callback, cancel; plain C) and `tts-jni.c` (JNI for `nodellm.gateway.SherpaRuntime`). Exported symbols: `SherpaOnnx*`,
  `nodellm_speech_*` and the `Java_nodellm_gateway_SherpaRuntime_*` entry points only. Android library NEEDED: libm, libdl, liblog, libc; LOAD alignment 16 KB.
- Port: `TextToSpeech` (`synthesize(text, voice, speed, language, PcmSink)`, `cancel`, blocking, chunks to the sink, a sink returning false cancels).
  `SherpaTextToSpeech` implements it for the Supertonic family (steps from the voice quality: Fast 3, Standard 5 = default, High quality 8; 120-character engine chunks; one synthesis at a time per engine). Threads: `SpeechThreads.planSynthesis` (performance cores minus one, at most 4; the `speechThreads` setting overrides) and the engine's threads are confined to the performance cores by CPU mask (`TtsCpuSets`, read from the cpufreq topology, nothing hard-coded).
- Queue: `TtsService` submits one `JobEngine.submitNative` job on endpoint `audio.speech` (master absolute priority, endpoint and key priorities, queue limits).
  Synthesis jobs run in the audio lane (see "Speaking while the model writes"): one at a time, beside a generation; the service never overlaps two syntheses.
- Residency: `TtsEngineHolder` over `IdleResident` (lazy load inside the job, unload after 5 minutes idle, counted pins for hands-free, external keep-loaded hook).
- Library: a voice is a multi-file package, not a registry entry. `core/TtsCatalog` lists the packages (revision, 7 files with size and SHA-256, languages, voices,
  license notice), `TtsPackageStore` keeps `models/tts/<id>/` (complete) and `<id>.partial/` (downloading, never listed); a package appears by one directory rename
  after every file passed size and SHA-256. `TtsPackageDownload` reuses `DownloadTransfer` (resume, retry, pause offline) per file with a journal `tts-download.json`.
  The master selection is `tts-model.json` (id, voice 0..255, speed 0.8..1.3, atomic).
- Catalog entry (verified against the Hugging Face API on 18 Dec 2026): `csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11` @ `cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4`
  (repackaging of `Supertone/supertonic-3` @ `3cadd1ee6394adea1bd021217a0e650ede09a323`), 145,295,768 bytes in 7 files, 31 languages (Italian default), voices F1-F5 and M1-M5,
  44.1 kHz. `tts.json` is a git blob without an LFS id: its SHA-256 `42078d3a...` was computed from the pinned revision.
- License: BigScience OpenRAIL-M. The use restrictions (Attachment A, verbatim) are shown before the download and `POST /api/admin/models/tts/download` answers 400
  `LICENSE_NOT_ACCEPTED` unless the request carries `"acceptLicense": true`. Audio replies carry `X-Synthetic-Audio: true`; the machine-generated note is shown with the voice.
- Admin API (master, phone only): `GET /api/admin/models/tts` (also under `tts` in `GET /api/admin/models`), `POST .../tts/download` `{package, acceptLicense}`,
  `POST .../tts/download/pause|resume|cancel`, `PUT .../tts` `{id|null, voice?, speed?}`, `DELETE .../tts/<id>`.
- `GET /api/capabilities` has `textToSpeech`: `{available, reason, code: null|NO_MODEL|ENGINE_UNAVAILABLE|STARTING, model, languages, defaultLanguage, sampleRate, voices}` (`engineError` for the master only).
- `POST /v1/audio/speech` (`docs/api.md`): JSON `{model?, input, voice?, response_format: wav|pcm, speed?, language?}`, scope `inference:submit`, one queue job, the whole audio in the reply.
- Host: `--tts-model <folder with the 7 files>` and `--tts-library <libnodellm-speech.so>` (default `build/speech-onnx/host/libnodellm-speech.so`).

### Text preparation before synthesis (host verified; `SpeechTextPreparerChecks`)

`SpokenText` (markdown) and `SpeechTextPreparer` (language rules in `ItalianSpeech` and `EnglishSpeech`) are pure Kotlin, deterministic, no dependencies.
`NeuralSpeaker` always runs `SpokenText.sentences(answer, language)` before grouping; `POST /v1/audio/speech` runs it only with `"normalize": true`
(language: the request's, else the profile's, else the voice package default).
- Markdown (all languages): code fences, display and inline formulas, images, tables, rules, HTML tags, footnotes, bare URLs and emoji are dropped; links keep their
  text; heading, quote, bullet and numbered-list markers and emphasis marks are removed; leftover `` ` # | [ ] < > \ ^ `` are removed. With Italian or English a code block
  becomes one "Codice omesso." / "Code omitted." sentence (consecutive blocks once); with another language it is skipped. `$5 and $6` is not read as a formula.
- Italian and English only; any other language gets the markdown stripping only. Italian: cardinals to 10^15 (`3,5` "tre virgola cinque", `1.234` "milleduecentotrentaquattro",
  `-5` "meno cinque"), ordinals written `1º`/`2ª`, percent, `€ $ £` (with cents), times (`14:30` "quattordici e trenta", `00:00` "mezzanotte"), dates (`18/12/2026`, ISO),
  units (km, kg, °C, MB, GB, km/h, Hz, ...) and abbreviations (es., ecc., dott., sig., ...). English: `1,234.5`, `1st`..`21st`, `$3.50`, `3:30 pm`, slash dates read
  month first when valid (else day first), years as "twenty twenty-six", `e.g.`, `Dr.`, `etc.`. Leading-zero and over-15-digit numbers are read digit by digit or group by group. Italian `°` alone is "gradi" (degrees), never an ordinal.
- Sentence punctuation is kept, so the sentence boundaries and the `NeuralSpeaker` groups are unchanged; sentences over 300 characters are cut at a space after expansion.
- Property check: for `it`, 3000 random inputs never leave a markdown symbol or an ASCII digit in the output.
- Fractions and magnitudes (both languages): a standalone single-digit numerator over 2, 3, 4, 5 or 8 (`1/2` "un mezzo" / "one half", `3/4` "tre quarti" / "three quarters",
  `2/3` "due terzi" / "two thirds") is read as a fraction; dates, paths, URLs, versions and ratios inside words are not. Attached `M` and `k` and the words `mln`, `mld`
  (Italian) or `bn` (English) after a number scale it: `5M` "cinque milioni", `10k` "diecimila", `2,5 mld` "due virgola cinque miliardi". `MB`, `MiB` and other units are
  never read as magnitudes; a space before a single letter (`5 M`) is left as written.
- Dates without a year (decided): `12/05` is "dodici maggio" and `05/12` "cinque dicembre" in Italian; English follows the existing month-first rule of full
  dates, so `12/05` is "December fifth" and `05/12` "May twelfth". A slash pair is a date only when one component is written with two digits (a leading zero
  counts: `1/08` "primo agosto") and day and month are valid; single-digit pairs (`1/2`, `3/4`) stay fractions. The slash is never spoken in a date. Full dates
  keep their form: `12/05/2026` "dodici maggio duemilaventisei", `12/05/2026` in English "December fifth, twenty twenty-six". A slash inside a URL, path or word is
  never a date. Limits: an ambiguous English short date (`12/05`) is read by the US order, and a pair that is not a valid date (`12/13`) is left as written.
- Versions (decided): a dotted number with two or more dots, or a leading `v` with one dot, is read with "punto" / "point" between the parts: `1.4.0` "uno punto quattro
  punto zero" / "one point four point zero", `v1.4` "uno punto quattro" (the `v` is dropped). Thousands stay thousands: a number whose dot groups are all exactly
  three digits (`1.234`, `1.000.000`, `1.234.567`) is read as one number, so `1.234.5` is a version. `1.4` alone is still a decimal.
- Italian counts: `1.000.000` "un milione", `2.000.000 persone` "due milioni di persone", `2.000.000 €` "due milioni di euro"; "di" is added only after a million or
  billion count, before a following word (not before `e`, as in "un milione e mezzo").
- Not done: Italian `°` as ordinal, gender agreement beyond units and ordinals, fractions with other denominators or numerators above 9 (`10/3`), and fractions with a minus sign (`-1/2`).
  The browser's `web/speech-text.js` is a separate, markdown-only implementation and does not normalize numbers.

### Measured on the host (x86-64, 12 logical cores, 4 ONNX Runtime threads, CPU, 5 steps, `SupertonicSmokeChecks`, one run, not a benchmark)

Load 0.6 s. Three Italian sentences (65, 103, 75 characters): audio 5.09, 8.01 and 6.45 s, generation 0.99, 1.34 and 1.02 s, RTF 0.195, 0.168, 0.158 (median 0.168),
time to the first audio 0.97 to 1.34 s (the first chunk is the whole sentence when it is under 120 characters). WAV files for listening: `build/speech-samples/supertonic3-it-service-*.wav`.
Nobody has judged the voice quality. Nothing here was run on a phone: the phone speed gates of `docs/tts-plan.md` are open.

### Node voice in the LAN page (host verified: `tools/node_voice_checks.mjs`, `VoiceTurnChecks`)

- The voice turn's `speak` event gains `audio: "node"`, `voice` (the master's selected voice name) and `speed` while `textToSpeech.available` (`TtsService.speakHint()`); otherwise
  it has no such fields. The node never enqueues synthesis for a browser: the page does, after the `answer`, so TTS follows the LLM job and runs under the client's own key,
  budget and priority (a client never gets master priority). The phone's in-process hands-free ignores the hint (it speaks with `NeuralSpeaker`).
- `web/node-voice.js` sends one `POST /v1/audio/speech` per sentence (`response_format: wav`, `normalize: true`, `language` only when the model lists it, `voice`/`speed` from the event),
  keeps at most two sentences ahead (in flight or buffered), plays them in order with an audio element (first audio after the first sentence), and `cancel()` (barge-in, Stop, new
  message, sign-out) aborts the requests, stops the audio and drops the queue. A failed sentence does not stop the next one; the reason is shown once.
- Which voice speaks (`currentOutput` in `web/speech-output.js`): the phone's own voice when the app port is attached; else the node voice when a voice model is active (LAN
  browsers, capabilities read after sign-in); else the browser's `speechSynthesis` on LAN browsers only. Inside the app page nothing else speaks (the native bridge is text-only and the
  page has no key), so without the port the message is "No voice model is active. Install one in Models." The same message appears when no voice exists at all.
- The message long-press menu always offers "Read aloud"; it uses the same selection, so it speaks with the node voice on LAN pages.
- Limits: not run in a real browser or on a phone (fake fetch and audio only); browser autoplay rules can block the first audio when hands-free was not started by a tap (reported as a notice).

### Read aloud in the app page (18 Dec 2026; host verified, Android COMPILED, NOT verified on a phone)

The master page's read-aloud and any page speech go through the speech port to `PageSpeech` (gateway) and the same `Speaker` choice as hands-free (`AppSpeaker`:
`NeuralSpeaker` with `SpokenText` preparation and language first, the platform engine only when no app voice is active). Each sentence is one `speak {id,text,lang}`; they
are queued in order (a Speaker speaks one text at a time), each runs as a master TTS job in the global queue, and the port sends `done {id, problem?}` per text. A refusal
(`ok:false`) or a failed text carries `problem`; with no voice at all it is "No voice model is active. Install one in Models.", and the voice check (`voices`) returns it too, so
the page shows it instead of a text-to-speech settings hint. `cancel` stops the speech and drops the queue; one `AppSpeaker` (reference counted) serves both the page and hands-free through `SharedSpeaker`, so a single owner of the audio output exists and the two never play
together. The hands-free answer takes precedence: it stops a running read-aloud (reported finished with "The hands-free answer is speaking.", so the page does not wait) and a
read-aloud that arrives during the answer is refused with the same text; stopping read-aloud never stops the answer (`SharedSpeakerChecks`). The optional `voice`/`speed` fields are not part of the port yet.

### Voice memory (host verified; Android COMPILED, not verified on a phone)

- `TtsMemory` (core) gives the RAM a voice package takes while speaking. Without a measurement of the resident engine this is an
  ESTIMATE scaled from the package size: `packageBytes x 298 MiB / 145,295,768 bytes`, the reference being run j (loading and speaking
  the Supertonic 3 int8 package raised the peak PSS by 298 MiB). One point only: a second engine family needs its own measurement.
- The app does not measure the resident delta of the voice engine, so every figure is labelled `estimate`. A positive measured
  figure, when one exists, is selected and labelled `measured` (`TtsMemory.figure`).
- Models > Text to speech: each package shows "Uses about N MiB while speaking (estimate); unloaded after 5 min idle".
- Status (`/api/status`, field `voiceModel`, native only): `state` (`none`, `loaded`, `unloaded`), `loaded`, `activeName`,
  `residentBytes` (only while loaded), `estimateBytes`, `basis`, `idleUnloadSeconds`. Memory section shows
  "Voice (TTS)": "Name · Loaded · N MiB (estimate)" or "Name · Unloaded (loads on demand)". No paths.
- Checks: `TtsMemoryChecks` (core), `tools/tts_model_web_checks.mjs`, `tools/status_hardware_checks.mjs`.

### Playback failures and cancellation (host verified `NeuralSpeakerChecks`, `SpeechQueueChecks`; Android COMPILED only)

- `BufferedPlayer` survives a device that throws on write (the `AudioTrack` is opened lazily on the first write): the failure is recorded, writers are released, `finish` returns and
  the speaker reports "The phone could not play audio." instead of waiting for ever (`finish` is also bounded by the queued audio's duration plus 15 s). The synthesis job is no longer
  left holding the global queue until the 300 s wait.
- `AndroidPcmPlayer` builds the `AudioTrack` outside its lock, so `stop` (barge-in) never waits for the track to open; a track finished after a stop is released.
- A cancel that reaches the native engine before it took its own ticket, or that the engine clears at the start of a call (TTS `cancel` flag), is repeated every 25 ms while the call runs
  (`StopWatch`, used by `SpeechService` and `TtsService`), so the call still ends.
- `TtsPackageDownload`: a pause or cancel that arrives while a file is verified is no longer overwritten by the worker's VERIFYING or DOWNLOADING state.
- `VoiceTurnPump` attributes an unexpected failure to the stage the turn reached (`stt` until the `answering` event, then `llm`).

### Not done and limits

Thermal back-off, listening comparison of Fast/Standard/High quality, a RAM fit verdict for voice packages (the Models page shows the
estimate line only), a TTS entry in the residency mode setting, Hub search for other voice packages (only the bundled catalog is offered). The Android library was executed on a phone in the runs of 18 Dec 2026 (see above).

### Checks (host)

`TtsPackageChecks` (core: catalog, store), `TtsModelSelectionChecks`, `TextToSpeechPortChecks`, `TtsQueueChecks`, `TtsEngineHolderChecks`, `SpeechSynthesisRouteChecks`,
`TtsModelAdminRouteChecks`, `TtsMemoryChecks`, `TtsPackageDownloadChecks` (download, checksum failure, resume, journal, offline, `VoiceModels`), `SupertonicSmokeChecks` (real engine, SKIPs when the library or package is missing).


### Dynamic encoder window, device-measured (21 Dec 2026)
Phone, 4 threads, Italian, CPU 27 C, APK 4d3d5b19: whisperMs / rtf for 2.05 s 428/0.21, 2.09 s 611/0.29, 3.35 s 465/0.14, 4.55 s 641/0.14, 4.52 s 582/0.13, 7.40 s 1043/0.14, 8.54 s 1246/0.15. 6 of 7 clips correct (one short clip misheard). A full-window comparison on the phone is not exposed by any setting.

### Warm-up on the phone (21 Dec 2026)
APK bd5048b0 (libnodellm-stt a010c451), 4 threads, Italian, silent, via the LAN API with a temporary key (revoked).
| Case | loadMs | whisperMs | audioS | rtf |
| --- | --- | --- | --- | --- |
| First call after launch, no warm-up (it01) | 776 (model load 754) | 487 | 2.05 | 0.24 |
| Second clip (it02, repetition guard output) | 7 | 5565 | 8.21 | 0.68 |
| Third clip (it03) | 4 | 416 | 2.49 | 0.17 |
| After `POST /v1/audio/transcriptions/warm` (it01) | 10 | 424 | 2.05 | 0.21 |
`/warm` answered 202 `warming` and, once the engine was warmed, 202 `ready`; log `stt warm-up done loadMs=20 warmMs=627`; the job list stayed empty (not a queue job).
Limits: the engine was still resident after more than 8 minutes idle (residency decision keeps it), so a cold state after unload was not reproduced and the load-included first call cannot be compared with a warmed one; the veto while the model generates is unobservable once the engine is `ready` and stays covered by `SpeechWarmupChecks` only. An earlier run saw whisperMs 3662 on the first call after an install; here 487, so that first-call slowness is not reproducible by launch alone.

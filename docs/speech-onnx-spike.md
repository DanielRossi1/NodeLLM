# Spike: sherpa-onnx as the second speech runtime (2026-12-17)

Status: technical feasibility only. Built and smoke-tested on the Linux x86_64 host; the Android arm64 library was BUILT and
inspected (exports, imports, alignment, size) but NEVER RUN: no phone was used. Nothing here is wired into the product, the APK or
`tools/ci/bootstrap.sh`. All timings are host-only (12 logical cores, 4 ONNX Runtime threads, CPU provider) and say nothing about the phone.

## Recommendation

Adopt sherpa-onnx (C API only) as the neural speech runtime behind two narrow adapters, in this order:

1. STT: `SpeechToText` implementation for Parakeet TDT 0.6B v3 int8 (transducer). Italian and English transcribed correctly on host,
   RTF 0.05 to 0.08. Keep whisper.cpp as the other implementation of the same interface.
2. TTS: a new `TextToSpeech` interface with one implementation over sherpa-onnx. Supertonic 3 works today (Italian included).
   Pocket TTS Italian does NOT work in the pinned release (see below). Every synthesis is a global-queue job that is enqueued after the
   LLM job completed, exactly as in `docs/speech.md`; the engine call is one blocking function (text in, final PCM out), cancellable
   through the progress callback returning 0.
3. VAD (Silero) stays on the capturing side as in `docs/speech.md`; `libnodellm-speech` can also serve it (it runs at RTF 0.005).

Blockers before product integration: peak RSS of Parakeet (1.7 to 1.9 GB on host, to be measured on the phone with a memory cap in
`SpeechMemory`), Supertonic's OpenRAIL-M pass-through, and the Italian Pocket TTS gap. Offer Supertonic only as an opt-in, user-downloaded
model (not bundled), with its use restrictions shown at download time.

## Pins

| Item | Pin | Verified |
| --- | --- | --- |
| sherpa-onnx | tag `v2.0.4` (latest release, 2026-12-09), commit `4d40f91e0ddedf4bc7937aee5a2ca5862785a745`, archive `https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/<commit>` sha256 `471fe179fc14b19e7b37361c0b6db219fc3e9b739bb07d90b04c4ef7d52f0587` | sha256 computed here; recorded in `tools/ci/pins.env` |
| ONNX Runtime host | official Microsoft `onnxruntime-linux-x64-1.28.2.tgz`, sha256 `d7209b8751b27b862b0c76332c2e20e203396edb5dab700ecf4bb485cf147415` | computed here |
| ONNX Runtime Android | `onnxruntime-android-arm64-v8a-static_lib-1.28.2.zip` from `csukuangfj/onnxruntime-libs` v1.28.2 (sherpa-onnx's own pin), sha256 `bc68410f35f13df82c260830bf476ee5565f5efd0ec7622297829a929613c6c0` | matches the hash in sherpa-onnx `cmake/onnxruntime-android-aarch64-static.cmake` |
| ONNX Runtime host static (sherpa default) | `onnxruntime-linux-x64-static_lib-1.28.2-glibc2_17.zip`, sha256 `2dada92465b40a16fb5011956d93eaf90e3091cf621a953e5371a5e6a687794e` | NOT used, see "Host ORT" |

No official Microsoft static Android archive exists in this spike: the official Android artifact is a Maven AAR with a shared
`libonnxruntime.so`. The static NDK build above is a third-party rebuild of the MIT-licensed source; a product decision should either
accept that provenance or build ONNX Runtime 1.28.2 from the official source tag with the NDK (not attempted).

Host ORT: the static x64 archive was compiled with GCC 11.2 and crashes in `std::regex` (`DeviceDiscovery::GetPciBusId`, "free(): invalid
pointer") once linked with the current libstdc++ (GCC 16.2.1), with static or dynamic libstdc++. The host therefore links the official shared
build, shipped next to `libnodellm-speech.so` with an `$ORIGIN` rpath. Android is unaffected (static libc++).

### Transitive dependencies compiled into the library (all fetched by sherpa-onnx CMake with SHA-256)

| Component | Version | License |
| --- | --- | --- |
| sherpa-onnx | 2.0.4 | Apache-2.0 |
| ONNX Runtime | 1.28.2 | MIT |
| kaldi-native-fbank | 1.23.3 | Apache-2.0 |
| kaldi_native_io | 1.23.2 | Apache-2.0 |
| kaldi-decoder | 0.6.5 | Apache-2.0 |
| kaldifst | 1.9.2 | Apache-2.0 |
| kaldi-hmm-gmm | 1.4.0 | Apache-2.0 |
| OpenFst (k2-fsa fork) | 1.8.5-2026-11-21 | Apache-2.0 |
| kissfft | febd4cae... | BSD-3-Clause |
| utf8proc | 2.12.0 | MIT |
| simple-sentencepiece | 0.7 | Apache-2.0 |
| nlohmann/json | 3.12.0 | MIT |
| Eigen (headers; pulled by the kaldi build) | 5.0.1 | MPL-2.0 (Apache-2.0 files also in the tree) |
| LLVM libc++ (Android, static) | NDK 30 | Apache-2.0 with LLVM exceptions |

Disabled and not compiled: PortAudio, websocket/asio, speaker diarization (hclust-cpp), Java/JNI, Python, binaries, tests. The Android
library still exports the diarization and speaker-embedding C functions (they come with the C API object), but their implementations are
`SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF` stubs; do not advertise them.

## espeak-ng and piper-phonemize: absent (evidence)

- Upstream removed espeak-ng in v2.0.0: `c-api.h` documents every `data_dir` field as "Ignored since v2.0.0"; neither `CMakeLists.txt`,
  `cmake/*.cmake` nor `sherpa-onnx/csrc/CMakeLists.txt` fetches or builds anything named espeak or piper-phonemize
  (`grep -rniE "espeak-ng|piper.phonemize"` over cmake files and csrc: only deprecation comments and log strings).
- The configure/build directories contain no espeak or phonemizer dependency (`_deps` lists only the table above).
- Final artifacts: `strings` on both `libnodellm-speech.so` builds finds only the upstream warning texts ("espeak-ng is no longer used",
  "provide phoneme_codepoints ... external phonemizer"); no `espeak-ng-data`, no phoneme dictionary, no espeak symbol in `nm`.
  The VITS/Piper model paths remain but need a caller-supplied phonemizer, which we do not provide. Hits for "eSpeak" in a naive grep are the
  substring of `OfflineSpeakerDiarization` and `Speaker...`.
- Consequence: models that formerly needed espeak (Kokoro, Kitten, Piper) are not usable here without an external phonemizer; that is a
  feature for licensing, a limit for language coverage.

## Build

```
tools/build-speech-onnx.sh host       # build/speech-onnx/host/libnodellm-speech.so + libonnxruntime.so.1.28.2
tools/build-speech-onnx.sh android    # build/speech-onnx/android/lib/libnodellm-speech.so (arm64-v8a, android-28, NDK from .tools)
```

Wrapper: `native/speech-onnx/CMakeLists.txt` links sherpa-onnx (built first as static libraries: offline ASR, offline TTS, VAD, C API) with
`--whole-archive` on the C API only, `-Bsymbolic`, a version script exporting `SherpaOnnx*` and `nodellm_speech_runtime` only, `--gc-sections`,
16 KB page alignment on Android. Verified: 192 exported dynamic symbols on both targets, 191 `SherpaOnnx*` plus one first-party; no ONNX Runtime
symbol is visible to other libraries (on Android ORT is static and hidden; on host `libonnxruntime.so` is a separate file by design).
`libnodellm-speech.so` NEEDED on Android: `libm`, `libdl`, `liblog`, `libc` only (no `libc++_shared`).
`native/speech-onnx/speech-smoke.c` is the host smoke driver (spike code, C API only).

Cross-check with the existing libraries: it shares no ggml, so it cannot interpose `libnodellm` or `libnodellm-stt`.

## Sizes

| Artifact | Unstripped | Stripped | gzip -9 of stripped |
| --- | --- | --- | --- |
| Android arm64 `libnodellm-speech.so` (ORT static inside) | 877,585,440 B (debug info of the static ORT) | 24,779,376 B | 9,467,047 B |
| Host x86_64 `libnodellm-speech.so` | 11,362,048 B | 9,490,696 B | n/a |
| Host `libonnxruntime.so.1.28.2` (official) | n/a | 24,277,040 B | 8,856,285 B |

APK estimate (arm64-v8a only, estimate, not a build): +24.8 MB installed if native libraries are stored uncompressed (16 KB aligned, as the
other libraries), about +9.5 MB download size when compressed. For comparison, `libnodellm-stt.so` is 14.1 MB and `libllama.so` 36.4 MB.
Model weights are not in the APK; they are library downloads (below).

## Models used (downloaded to `build/speech-models/`, NOT tracked)

| Model | Source, pinned revision | Files and sha256 (first 16 hex) | License of weights |
| --- | --- | --- | --- |
| Parakeet TDT 0.6B v3 int8 | `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` @ `47ae16ffe8296c615b38407145d645adf5f9e8c0` | encoder 269c3819b33395c9 (653,312,901 B), decoder 0222a86147299d4d, joiner cbd02f3696e99449 | CC-BY-4.0 (NVIDIA; attribution required) |
| Silero VAD | sherpa-onnx release `asr-models/silero_vad.onnx` | 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6 | MIT (snakers4/silero-vad) |
| Supertonic 3 int8 | `csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11` @ `cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4` (mirror of `Supertone/supertonic-3` @ `3cadd1ee6394adea1bd021217a0e650ede09a323`) | text_encoder c7befd5ea8c31197, vector_estimator 20cd86fa5c6effed, vocoder e923d60f53f95eb1, duration_predictor c3eb91414d5ff8a7, voice.bin 67d5209b0ee8ce6c | BigScience OpenRAIL-M (the mirror's LICENSE file says MIT: that is the sample-code license, the README states the model is OpenRAIL-M) |
| Pocket TTS English int8 (control) | `csukuangfj2/sherpa-onnx-pocket-tts-int8-2026-01-26` @ `4145e1e8ec6c81dc73a28641c6ab031ab57ea5b3` | lm_main bfc0c7e7e3d72864, lm_flow 8d627d235c44a597, encoder e8f2f6d301ffb96e | CC-BY-4.0 weights, Apache-2.0 code (per that repo's README) |
| Pocket TTS Italian int8 | `jiangzhuo9357/pocket-tts-it-onnx` @ `ef411ba83cd0aa509519d03bd57091dd8e685c16` (re-export of the KevinAHM web bundle `italian`) | flow_lm_main f43ce4d823471095, flow_lm_flow 21b2bec2f9ae4323, mimi_encoder 9877964347896de5, mimi_decoder f120bc5cddca9514, text_conditioner 5cbccc5923b4b0ee, voices.bin 8225b97837ef0798 | CC-BY-4.0 per the card; third-party re-export, chain to Kyutai's gated repo not verified |

Test audio (provenance): `test-fixtures/speech/jfk.wav` (repo fixture); Italian: LibriVox "Il giornalino di Gian Burrasca" by Vamba, chapter 1,
internet archive item `il_giornalino_di_gian_burrasca_0910_librivox1`, public domain (`licenseurl` publicdomain), file
`gianburrasca_001_vamba_64kb.mp3` sha256 `d59b4fbff890b936e729d3872f4c59ad8e7d62cfaf403bc942699dfa062d26e2`, 25 s cut from 0:30
(`build/speech-fixtures/it-librivox-gianburrasca-25s.wav`). The reader's voice is also the Pocket cloning reference (10 s, `it-ref-10s-24k.wav`).

## Host measurements (host only)

ASR, Parakeet int8, 4 threads, greedy:

| Clip | Audio | Decode | RTF | Peak RSS | Load |
| --- | --- | --- | --- | --- | --- |
| jfk.wav | 11.0 s | 0.60 s | 0.054 | 1701 MB | 3.7 s |
| Italian LibriVox | 25.0 s | 1.94 s | 0.078 | 1875 MB | 3.9 s |

- jfk: "And so, my fellow Americans, ask not what your country can do for you, ask what you can do for your country." (exact).
- Italian: "Di Vamba 20 settembre. Ecco fatto. Ho voluto ricopiare qui in questo mio giornalino il foglietto del calendario d'oggi che segna
  l'entrata delle truppe italiane in Roma e che è anche il giorno che sono nato io, come ci ho scritto sotto, perché gli amici che vengono in
  casa si ricordino di farmi il regalo. Ecco intanto la nota dei regali avuti fini." Fluent, accents and apostrophes correct; no reference text
  was aligned, so no WER is claimed. The model returns no language id in this API path.
- Silero VAD: RTF 0.004 to 0.006, 4 and 5 segments on the two clips, 34 to 36 MB peak RSS.
- The 1.7 to 1.9 GB peak is large for a phone: the 653 MB int8 encoder plus ONNX Runtime arenas. The phone budget must be measured.

TTS, 3 Italian sentences, 4 threads (sentences: a date with time and a number; "3 biglietti ... meeting ... 1.250 euro"; "download dell'update ... backup").
"First chunk" is the first progress callback; Supertonic delivers one chunk per text chunk, so time to first audio equals the whole sentence.

| Model | Audio | Gen time | RTF | Time to first audio | Peak RSS | Load |
| --- | --- | --- | --- | --- | --- | --- |
| Supertonic 3 int8, `lang=it`, sid 0, 8 steps, 44.1 kHz | 10.9 s | 2.62 s | 0.240 | 2.62 s | 297 MB | 0.6 s |
| (same) | 8.5 s | 2.16 s | 0.256 | 2.16 s | 291 MB | 0.5 s |
| (same) | 8.3 s | 2.15 s | 0.259 | 2.15 s | 307 MB | 0.5 s |
| Pocket TTS English control, 24 kHz, 1 short sentence | 2.5 s | 1.14 s | 0.459 | 1.02 s | 587 MB | 0.6 s |

Pocket TTS Italian: NOT WORKING in sherpa-onnx v2.0.4. The Italian bundle (KevinAHM schema v2: `insert_bos_before_voice`, `bos_before_voice.npy`,
predefined voices as KV prefixes) loads, but the sherpa pocket implementation never sees the end-of-sequence logit and runs to its 500-frame
cap, producing 40 s of constant-energy audio for each sentence (RMS about 0.08 flat, no pauses): garbage, so those WAVs were deleted and no
Italian Pocket numbers are reported. The English model works with the same code, which isolates the gap to the Italian bundle format. Options:
patch sherpa-onnx (BOS-before-voice and the v2 state layout), use CrispASR's ggml runtime (`cstr/pocket-tts-GGUF` has `pocket-tts-italian-q8_0.gguf`;
a different runtime, not evaluated), or wait upstream. Voice provenance for Pocket is also unresolved: the eight predefined voices (alba, azelma,
cosette, eponine, fantine, javert, jean, marius) are Kyutai's, in a gated repository (`kyutai/pocket-tts`, prohibited-use prompt including voice
cloning without consent); their original sources and licenses were not verified. In sherpa the voice is zero-shot cloned from a reference clip
supplied by the caller, which makes consent and provenance a product concern.

llama.cpp alternative: the vendored `.tools/llama.cpp/tools/tts` (`llama-tts`) supports Qwen3-TTS (languages include `it`, speaker reference
audio), not Pocket TTS (no Pocket support in the vendored tree). Not built or measured (a 1.7B model, heavy for a phone); noted as a candidate for a
later quality comparison only.

Samples for the owner's listening test (host, WAV): `build/speech-samples/supertonic3-it-1.wav`, `supertonic3-it-2.wav`, `supertonic3-it-3.wav`,
`supertonic3-en-control.wav`, `pocket-tts-en-control.wav` (control that the Pocket path works). Reference and ASR clips are in `build/speech-fixtures/`.
No audio was listened to by the agent: quality of the voices is unjudged.

## Licenses and risks

- Supertonic upstream repo `supertone-inc/supertonic` moved to `supertone-oss-archive/supertonic` and is archived (read-only, last push 2026-09-09).
  Weights remain on Hugging Face; no fixes or new voices should be expected. sherpa-onnx carries its own inference implementation.
- OpenRAIL-M pass-through: the model license requires that anyone redistributing the model or derivatives carries the same use restrictions
  (Attachment A: no unlawful use, no minors exploitation, no false information to harm, no PII, no impersonation or deepfakes without consent,
  no medical advice or interpretation, no automated decisions on legal rights, no law-enforcement/justice use, no discrimination, and no
  publishing generated content without disclosing it is machine generated). The "machine generated" disclosure applies to content placed
  "in any context": a node that serves synthesized audio to other users or services must surface that disclaimer. Do not bundle the weights;
  make it an explicit user download with the restrictions shown, and let the master see and accept them. The same restrictions bind the people
  using the node's `/v1/audio/speech`.
- CC-BY-4.0 (Parakeet, Pocket): attribution notice required in the app's third-party notices.
- ORT static Android build is a third-party rebuild (see Pins); host uses the official binary.
- Peak memory: Parakeet needs 1.7 to 1.9 GB on host; the phone may not afford it beside a chat model. Whisper small/base remains the low-memory STT.
- Thermal and speed on the phone are unknown; the Android library has never been executed. The static ORT may assume CPU features
  (dotprod/fp16) that must be checked at runtime on the phone as for `libnodellm-stt`.
- Unrelated to the Pocket gap: Supertonic exposes 44.1 kHz audio, resampling for playback and for echo-cancellation reference is the caller's task.

## Integration shape (next step, not done)

- `SpeechRuntimeLibrary` adapter (Kotlin, behind `NativeLibraryLoader`): loads `libnodellm-speech` (Android: `System.loadLibrary`; host: absolute
  path, with `libonnxruntime.so.1` beside it) and exposes a minimal JNI or JNA-free surface for: create/destroy offline recognizer (transducer
  paths), `transcribe(pcm16k) -> text`, create/destroy TTS (model family and file paths), `synthesize(text, speakerId, speed, lang) -> PCM + rate`
  with a cancel flag read in the progress callback. Prefer a small first-party C shim in `native/speech-onnx/` over exposing upstream structs to the JVM.
- `ParakeetSpeechToText : SpeechToText` next to `WhisperSpeechToText`; the library kind `stt` gets a second family (sherpa transducer folder, three
  ONNX files plus `tokens.txt`) next to the ggml `.bin` files, with RAM estimates labelled ESTIMATE until measured.
- `TextToSpeech` interface (text, voice id, language, speed -> final PCM and sample rate), implementations: platform voices (phase 2) and sherpa neural
  voices. A TTS job is submitted to the global `JobEngine` queue only after the LLM job completed, with the endpoint `audio.speech`, master priority
  honored like any job; engine memory counted by `SpeechMemory`.
- Model selection by the master: Parakeet vs Whisper for STT, platform vs neural voice for TTS. Keep neural TTS models out of the default set and gated by
  the license acknowledgement above.
- Before any of this: run `speech-smoke` on the phone (RSS, RTF, thermals) and re-test Pocket Italian against a patched or newer sherpa-onnx.

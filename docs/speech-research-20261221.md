# Speech research, 21 Dec 2026: faster Italian STT, Italian phonemizer, Supertonic quality

Desk research only; nothing here was run on the phone. Legend: FACT = read in a cited source or in this repo; CLAIM = vendor/community statement, not checked
by us; UNVERIFIED = our expectation, must be measured on the phone. Constraint: everything in-app on the phone CPU, no cloud/external engine, no GPL.

## State of the repo (FACT)

- `native/stt/stt.cpp` loads whisper.cpp with `use_gpu = false` and builds `whisper_full_params` with greedy/beam, `n_threads`, language, translate, and an
  internal Silero VAD (`ggml-silero-v6.2.0.bin`). It sets neither `audio_ctx` nor `flash_attn` (context param) today.
- Whisper files are user-selected `ggml-*.bin` from `ggerganov/whisper.cpp` (`docs/speech.md`); there is no fixed shipped model id. `ModelFileNames.kt`
  names tiny, `base.en-q5_0` and `large-v3-turbo` as examples.
- sherpa-onnx pinned v2.0.4 (upstream latest release, 9 Dec 2026). v2.0.0 removed espeak-ng and piper-phonemize.

## 1. Faster STT for short Italian utterances

### Findings

- `audio_ctx` (whisper.cpp `whisper_full_params.audio_ctx`, CLI `--audio-ctx`): the encoder normally uses 1500 positions (30 s). Upstream commit text:
  setting 512 runs "about 3 times faster, processing about 10 s of audio", and "the transcription quality drops" (FACT, whisper.cpp commit
  `1b7a7df`, see Sources). Stock Whisper was trained on 30 s windows and glitches when the context is cut (community write-up; CLAIM). There is no published
  Italian WER for stock models at reduced `audio_ctx`. The FUTO "ACFT" fine-tunes (`MahmoudAshraf/acft-whisper-large-v3(-turbo)`) are trained for
  dynamic context; their card reports Earnings22 (English) WER 15.28 full context vs 17.52 dynamic on stock large-v3 (2.1x) and 15.38 for the ACFT
  model at the same speed (CLAIM, TensorRT-LLM runs, English). Transferability to Italian and to ggml is UNVERIFIED.
- Rule for a safe setting (derived, UNVERIFIED): `audio_ctx = ceil(clip_seconds * 50) + margin`, rounded up (positions are 20 ms; 1500 = 30 s). Our clips are
  VAD-trimmed 2-4 s, so about 100-250 + a margin of ~64-100 positions; still never below ~256 until measured. Encoder cost is roughly linear in positions
  (attention is quadratic in part), so 4 s of speech in a 1500 window wastes ~85-90 percent of encoder FLOPs. This explains rtf 1.2-2.9 on short clips.
  Note the decoder is not affected.
- Flash attention: `whisper_context_params.flash_attn` exists; release notes (1.6.0) describe it for CUDA and Metal (CLAIM). No ARM-CPU benchmark found.
  Expect little or no gain, possibly a loss, on CPU; measure A/B with `bench`. Low priority.
- Quantization: Arm notes that only Q4_0 whisper models are accelerated by KleidiAI kernels in whisper.cpp (CLAIM, learn.arm.com). `q5_0`/`q8_0` shrink
  memory (important at 4.7 GB RAM with a 2.3 GB chat model) but q5 dequantization may cost speed on CPU; q8_0 usually near-lossless. Italian WER impact of
  q5/q8 not found; measure.
- Model size and Italian: the Whisper paper VoxPopuli Italian WER small 22.9 vs large 18.4 (FACT from paper table in search snippet; different
  data than our speech). Fine-tuned small on Common Voice 11 Italian: WER 12.3 (`Silemo/whisper-it`, CLAIM). No direct turbo-vs-small Italian
  table found; turbo has a 4-layer decoder (large-v3 encoder), so its encoder cost is large-class: too heavy on this phone (the ~800 MB q5 file plus
  encoder compute at 30 s context). With `audio_ctx` cut it may become usable but is UNVERIFIED.
- distil-whisper: no Italian distil model found in the searches (official distil models are English). Do not plan around it.
- Italian community checkpoints in ggml: `LocalAI-io/whisper-large-v3-turbo-it-ggml` (fine-tune on Common Voice 25 Italian, quantized variants). Heavy; license
  and WER not verified.
- sherpa-onnx alternatives:
  - Whisper through sherpa-onnx (ONNX) is supported; no reason to prefer it over whisper.cpp unless its int8 encoder is faster (UNVERIFIED).
  - NVIDIA Parakeet-TDT 0.6B v3: 25 European languages including Italian, automatic language detection (model card via search results). Int8 ONNX encoder
    ~622 MB (third-party re-host). CC-BY-4.0 (NVIDIA card; verify). Transducer, so cost scales with real audio length (no 30 s window), which is exactly the
    problem we have. 0.6B params is heavy for 4.7 GB RAM next to a 2.3 GB LLM (about 0.7-0.9 GB resident) and the release notes of sherpa-onnx v2.0.4 do not
    mention Parakeet v3 (the pre-converted sherpa bundle must be checked on the sherpa-onnx model page). Best quality-per-latency candidate to test. UNVERIFIED on the phone.
  - Canary (sherpa v2.0.x fixes): Canary 180M Flash covers en/de/es/fr only (from memory of the model card; verify), no Italian.
  - Moonshine: Italian is NOT supported for speech-to-text (README table: Italian is TTS-only; STT covers en, es, de, zh, ja, ko, vi, uk, ar, tl). Models MIT.
  - Streaming zipformer in sherpa-onnx: published lists show en, zh, bn, ko, fr; no Italian found.
- VAD trimming: already in the pipeline (Silero v6.2.0). Make sure the buffer passed to Whisper is the trimmed speech (+pad) and not padded silence; the
  saving only materializes if `audio_ctx` follows the clip length. Beam size 1 (greedy) and `no_context`, `single_segment`, no timestamps
  (`no_timestamps=true`) cut decoder work (whisper.cpp params; standard).

### Ranked recommendation

1. Dynamic `audio_ctx` from the trimmed clip length (clamped, see formula), greedy decoding, `no_timestamps`, `single_segment`. Expected: encoder time down
   2-5x for 2-4 s clips (derived from the 3x at 512 claim; UNVERIFIED), rtf 1.2-2.9 down to roughly 0.4-1.0. Quality risk: moderate for stock models
   (truncation glitches, repeated or dropped words); gate on an Italian regression set (WER and CER before/after at clip lengths 1-10 s), fall back to
   full context when the clip is longer than ~10 s or the first result is empty/repetitive.
2. Drop one model size when RAM is tight (small q5_0/q8_0 instead of larger), and prefer a quantized file to lower memory pressure, since the measured
   slowdown is worse under memory pressure. Measure q5_0 vs q8_0 speed and WER on Italian.
3. Test Parakeet-TDT 0.6B v3 int8 via sherpa-onnx offline transducer API as a replacement for short utterances. Expected: avoids the 30 s window;
   quality for Italian is strong on paper; risk is RAM (compare with the LLM resident size) and an extra bundle (~0.65 GB).
4. Flash attention on CPU: A/B test only; skip if not faster.
5. Dead ends: distil-whisper (no Italian), Moonshine (no Italian STT), turbo at full context.

### Exact knobs

- whisper.cpp (`whisper_full_params`): `audio_ctx` (int, 0 = full 1500), `n_threads` (use the 4 performance cores), `no_timestamps`, `single_segment`,
  `no_context`, `suppress_blank`, `temperature_inc = 0` (disable fallback re-decodes that multiply time), `greedy.best_of = 1`, `language = "it"` (skip
  auto-detect pass; auto-detect costs an extra encoder run on 30 s). `whisper_context_params`: `use_gpu=false`, `flash_attn` (A/B only).
- CLI for A/B on host/phone `whisper-bench`: `-ac N` / `--audio-ctx N`, `-fa`/`--flash-attn`, `-t N`.
- sherpa-onnx: `SherpaOnnxOfflineModelConfig.transducer {encoder, decoder, joiner}`, `model_type = "nemo_transducer"`, `num_threads`, `provider = "cpu"`,
  decoding `greedy_search`; Whisper config exposes `language`, `task`, `tail_paddings` (padding appended to the audio; v2.0.x notes list per-stream language overrides).

## 2. Italian G2P without GPL

### Findings

- Kokoro v1.0 (Apache-2.0 weights) consumes misaki-style IPA symbol ids from a fixed vocabulary of ~178 symbols (`config.json`/tokenizer in the model repo).
  Italian voices `if_sara` and `im_nicola` exist; upstream grades them low (C, little data; from our `docs/tts-plan.md`). Phonemes are fed as the
  tokens, so we only need text-to-phonemes, not espeak itself.
- sherpa-onnx v2.0.0 removed espeak-ng and piper-phonemize; releases to v2.0.4 add English number and symbol FSTs for Kokoro and fix long phoneme
  sequences, but do not mention an Italian phonemizer (FACT, GitHub releases page). So the caller supplies the phoneme code points
  (`phoneme_codepoints` in the generation config), as already noted in `docs/tts-plan.md`.
- `kokorog2p` (PyPI 0.9.17, repo Apache-2.0): lists Italian as a language-specific frontend producing Kokoro vocabulary; documentation fetched does not
  say whether it is rules or lexicon, and espeak/goruut are optional fallbacks. Read `docs/languages.md` and the Italian module in the repo before reuse: if
  rule-based and Apache-2.0, it is the best port reference (Python to Kotlin). Needs verification, we did not read the source.
- Rule-based Italian is feasible: orthography is largely phonemic. Hard parts: stress position (not written except final-accent words; need a
  lexicon of exceptions or a statistical guess, default penultimate), open/closed e/o (/e/ vs /ɛ/, /o/ vs /ɔ/), s/z voicing (/s/ vs /z/, /ts/ vs /dz/), gemination,
  `gli`, `gn`, `sc(i/e)`, `c/g` before front vowels, `qu`, vowel hiatus, loanwords, numbers, abbreviations. Permissive data to cut work: Wiktionary
  IPA (CC-BY-SA, attribution and share-alike implications: check against PolyForm terms), IPA-dict `ipa-dict` (MIT; check Italian coverage), Common-voice-based
  lexicons (license varies). Neural g2p (e.g. small ONNX seq2seq trained on Wiktionary) exists in the community; not verified, and training is excluded by project scope.
- Piper Italian voices need espeak-ng IPA (stress marks, specific symbol set from `phoneme_id_map`); a custom G2P would not reproduce espeak output
  exactly, so voice quality is undetermined. Kokoro is more tolerant because misaki-style phonemes are the documented interface, but the Italian voice
  training phonemes came from espeak too (Kokoro Italian was likely trained with espeak output; CLAIM, check Kokoro repo VOICES.md), so mismatches are possible.

### Effort estimate (UNVERIFIED, our judgment)

- Rule engine + exceptions table + number expansion for Kokoro vocabulary in Kotlin (`core`, pure, host-testable): about 600-900 lines, 3-5 working days.
- Validation: no oracle without espeak. Plan: listening test on 50 sentences, plus phoneme-level unit tests on hand-written gold words; an espeak-generated
  gold file can be created once on the host for tests only (output used as test data, not shipped; espeak is not linked).
- Risk: medium-high. Stress and e/o openness errors sound "foreign" and may leave Kokoro Italian no better than Supertonic. Do the cheap A/B first
  (below) before investing.

## 3. Supertonic quality levers

- FACT (package docs): `total_steps` 5-12, default 8; `speed` 0.7-2.0, default 1.05; 31 languages including `it`; v3 improves reading stability.
  sherpa-onnx v2.0.4 changed Supertonic: NFKD text normalization, chunking like the reference implementation, early stop via callback; "na" language tag in v2.0.0.
  Our measured steps/RTF (`docs/speech.md`): 8 steps RTF 0.55-0.60, 5 steps 0.36-0.39 on the phone.
- Levers to try: steps 8 -> 12 (RTF about 0.8-0.9 by linear scaling; check still < 1), speed 0.9-1.0 for clearer Italian, different style files (F1-F5, M1-M5),
  sentence-level chunking with natural punctuation, expand numbers and abbreviations in text before synthesis (sherpa normalizes only NFKD), avoid very long
  chunks.
- int8 vs fp: community int8 notes say roundtrip checks were done for English, German, Korean only; Italian untested (CLAIM). A CoreML int8 vector estimator reports
  RMSE ~0.016 vs FP16; the LiteRT card calls int8 estimator recommended and fp32 "auditory-identical" (CLAIM). So int8 degradation is probably small, but
  our complaint is Italian quality, so run a fp16/fp32 A/B on the host to rule int8 in or out (no app change needed).
- No newer Supertonic than v3 found. Upstream (`supertone-inc/supertonic`) is reported archived in `docs/tts-plan.md`; check for updates once.
- Weights license OpenRAIL-M (use restrictions travel with the model).

## Recommended next steps

1. Add `audio_ctx` (dynamic, from trimmed clip) plus `language=it`, `no_timestamps`, `single_segment`, `temperature_inc=0` to `native/stt/stt.cpp` behind
   settings; build an Italian regression set (20 clips, 1-10 s, your own recordings) and measure WER and rtf for ac in {full, 750, 512, 384, 256}. Phone must be in
   the measured state described in `docs/speech.md` (thermal, RAM).
2. Measure q5_0 vs q8_0 of small (and base) at the chosen `audio_ctx`; record RSS.
3. Try Parakeet-TDT 0.6B v3 int8 bundle through sherpa-onnx offline transducer on the phone; confirm the license and RAM next to the 2B chat model.
4. For TTS: host A/B of Supertonic steps 5/8/12 and int8 vs fp32 on the same Italian sentences; collect owner listening scores before any phonemizer work.
5. Only if Supertonic remains unacceptable: read kokorog2p's Italian frontend (Apache-2.0) and decide whether to port it to Kotlin, then run a listening
   comparison with Kokoro `if_sara`/`im_nicola` on the host.

## Sources

- whisper.cpp audio_ctx commit note: https://app.semanticdiff.com/gh/ggerganov/whisper.cpp/commit/1b7a7df793b76a78b3c11a309b1edfd195864087
- ACFT fine-tunes (short context): https://huggingface.co/MahmoudAshraf/acft-whisper-large-v3-turbo
- whisper.cpp releases: https://github.com/ggml-org/whisper.cpp/releases
- Arm whisper (KleidiAI Q4_0): https://learn.arm.com/learning-paths/servers-and-cloud-computing/whisper/whisper/
- Moonshine languages: https://github.com/moonshine-ai/moonshine
- sherpa-onnx releases: https://github.com/k2-fsa/sherpa-onnx/releases
- sherpa-onnx pretrained models: https://k2-fsa.github.io/sherpa/onnx/pretrained_models
- Parakeet-TDT 0.6B v3 (card and int8 ONNX re-host): https://huggingface.co/CoderViking/parakeet-tdt-0.6b-v3-onnx
- Whisper paper: https://arxiv.org/pdf/2212.04356
- Whisper small Italian fine-tune: https://huggingface.co/Silemo/whisper-it
- Italian turbo ggml: https://huggingface.co/LocalAI-io/whisper-large-v3-turbo-it-ggml
- kokorog2p: https://pypi.org/project/kokorog2p/ and https://github.com/holgern/kokorog2p
- Supertonic Python docs: https://supertone-inc.github.io/supertonic-py/quickstart/
- Supertonic 3 int8 community build: https://huggingface.co/q3146dq4/Supertonic-3-ONNX-INT8

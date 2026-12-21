#!/usr/bin/env python3
"""Host evaluation of whisper encoder-window settings on short Italian clips (docs/speech.md, "Short utterances").

Drives build/stt-host/libnodellm-stt.so through its C API (ctypes), one fresh handle per setting, with the same decoding and
Silero VAD defaults as the app (SpeechTuning.kt). The clip set comes from SttEvalCorpusKt (Supertonic voices, mild noise;
manifest.tsv). Metrics: WER and CER after the normalization of tools/stt_wer_eval.py; time is whisper_full wall time on this
host (a relative hint only, never a phone number).

    python3 -I tools/eval/stt-short-eval.py --model build/stt-models/ggml-small-q8_0.bin [--corpus DIR] [--out DIR]
"""
import argparse
import ctypes as C
import importlib.util
import statistics
import sys
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("stt_wer_eval", ROOT / "tools" / "stt_wer_eval.py")
wer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(wer)


class Options(C.Structure):
    _fields_ = [("beam_size", C.c_int), ("vad_model_path", C.c_char_p), ("vad_threshold", C.c_float), ("vad_min_speech_ms", C.c_int),
                ("vad_min_silence_ms", C.c_int), ("vad_speech_pad_ms", C.c_int), ("vad_max_speech_s", C.c_float),
                ("dynamic_audio_ctx", C.c_int), ("audio_ctx_margin", C.c_int), ("audio_ctx_min", C.c_int),
                ("short_clip_max_s", C.c_float), ("short_clip_fallback", C.c_int), ("fixed_audio_ctx", C.c_int)]


class Segment(C.Structure):
    _fields_ = [("text", C.c_char_p), ("no_speech_prob", C.c_float)]


class Result(C.Structure):
    _fields_ = [("language", C.c_char * 16), ("audio_ms", C.c_int64), ("processing_ms", C.c_int64), ("audio_ctx", C.c_int),
                ("segments", C.POINTER(Segment)), ("segment_count", C.c_size_t)]


def load_library(path):
    lib = C.CDLL(str(path))
    lib.nodellm_stt_load.restype = C.c_void_p
    lib.nodellm_stt_load.argtypes = [C.c_char_p, C.c_int, C.c_char_p, C.c_size_t]
    lib.nodellm_stt_configure.argtypes = [C.c_void_p, C.POINTER(Options), C.c_char_p, C.c_size_t]
    lib.nodellm_stt_transcribe.argtypes = [C.c_void_p, C.POINTER(C.c_float), C.c_size_t, C.c_char_p, C.c_int, C.c_int,
                                           C.POINTER(Result), C.c_char_p, C.c_size_t]
    lib.nodellm_stt_result_free.argtypes = [C.POINTER(Result)]
    lib.nodellm_stt_free.argtypes = [C.c_void_p]
    return lib


def read_wav16k(path):
    import numpy as np
    with wave.open(str(path), "rb") as w:
        rate, channels, width = w.getframerate(), w.getnchannels(), w.getsampwidth()
        data = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2" if width == 2 else "u1").astype("float32")
    data = data / (32768.0 if width == 2 else 128.0) - (0 if width == 2 else 1.0)
    if channels > 1:
        data = data.reshape(-1, channels).mean(axis=1)
    if rate != 16000:  # windowed-sinc low-pass then linear interpolation; only used for the two repo recordings
        cutoff = min(1.0, 16000 / rate) * 0.45
        taps = np.arange(-64, 65)
        kernel = np.sinc(2 * cutoff * taps) * np.hamming(129)
        data = np.convolve(data, kernel / kernel.sum(), mode="same")
        positions = np.arange(0, len(data) - 1, rate / 16000)
        data = np.interp(positions, np.arange(len(data)), data).astype("float32")
    return np.ascontiguousarray(data, dtype="float32")


class Setting:
    def __init__(self, name, dynamic=0, margin=0, floor=0, short_max=12.0, fixed=0, fallback=0):
        self.name, self.dynamic, self.margin, self.floor, self.short_max, self.fixed, self.fallback = name, dynamic, margin, floor, short_max, fixed, fallback


SETTINGS = [
    Setting("full1500"),
    Setting("fixed1000", fixed=1000), Setting("fixed768", fixed=768), Setting("fixed512", fixed=512),
    Setting("fixed384", fixed=384), Setting("fixed256", fixed=256),
    Setting("fastdecode_only", dynamic=1, floor=1500),
    Setting("fastdecode_fb", dynamic=1, floor=1500, fallback=1),
    Setting("dyn_m64_f128_fb", dynamic=1, margin=64, floor=128, fallback=1),
    Setting("dyn_m100_f256_fb", dynamic=1, margin=100, floor=256, fallback=1),
    Setting("dyn_m32_f64_fb", dynamic=1, margin=32, floor=64, fallback=1),
    Setting("dyn_m100_f256", dynamic=1, margin=100, floor=256),
    Setting("dyn_m150_f256_fb", dynamic=1, margin=150, floor=256, fallback=1),
    Setting("dyn_m100_f192_fb", dynamic=1, margin=100, floor=192, fallback=1),
    Setting("dyn_m128_f320_fb", dynamic=1, margin=128, floor=320, fallback=1),
    Setting("dyn_m64_f128", dynamic=1, margin=64, floor=128),
    Setting("dyn_m32_f64", dynamic=1, margin=32, floor=64),
    Setting("dyn_m16_f32", dynamic=1, margin=16, floor=32),
]


def run_setting(lib, model, vad, threads, setting, clips, reps):
    err = C.create_string_buffer(256)
    handle = lib.nodellm_stt_load(str(model).encode(), threads, err, 256)
    if not handle:
        sys.exit("load failed: " + err.value.decode())
    options = Options(1, str(vad).encode(), 0.5, 250, 300, 200, 28.0, setting.dynamic, setting.margin, setting.floor,
                      setting.short_max, setting.fallback, setting.fixed)
    if lib.nodellm_stt_configure(handle, C.byref(options), err, 256) != 0:
        sys.exit("configure failed: " + err.value.decode())
    out = {}
    try:
        for index, (clip_id, pcm) in enumerate(clips):
            best, text, ctx = None, "", 0
            for rep in range(reps + (1 if index == 0 else 0)):  # the very first call also warms caches; its time is dropped
                result = Result()
                pointer = pcm.ctypes.data_as(C.POINTER(C.c_float))
                status = lib.nodellm_stt_transcribe(handle, pointer, len(pcm), b"it", 0, threads, C.byref(result), err, 256)
                if status != 0:
                    sys.exit("transcribe failed: " + err.value.decode())
                joined = "".join(result.segments[i].text.decode("utf-8", "replace") for i in range(result.segment_count)).strip()
                ms = result.processing_ms
                ctx = result.audio_ctx
                lib.nodellm_stt_result_free(C.byref(result))
                if index == 0 and rep == 0:
                    continue
                if best is None:
                    text = joined
                best = ms if best is None else min(best, ms)
            out[clip_id] = (text, best, ctx)
    finally:
        lib.nodellm_stt_free(handle)
    return out


def implausible(manifest_rows):
    """Clips whose synthesized audio cannot hold their sentence (a TTS failure, e.g. 8 s for 'Grazie mille.'): excluded from
    the aggregate, still listed in the clip table. Allowed length: 0.15 s per character plus 1 s, after the 0.6 s of padding."""
    return {r[0] for r in manifest_rows if float(r[4]) - 0.6 > 0.15 * len(r[5]) + 1.0}


def write_summary(out, tag, results, refs, extra, excluded=frozenset()):
    base = results.get("full1500")
    summary = []
    for name, per in results.items():
        errors = words = char_errors = chars = 0
        times, catastrophic = [], []
        for clip_id, (text, ms, ctx) in per.items():
            if clip_id not in refs or clip_id in excluded:
                continue
            a = wer.align_words(refs[clip_id], text)
            ce, cn = wer.character_edits(refs[clip_id], text)
            errors += a.errors
            words += a.reference_words
            char_errors += ce; chars += cn
            times.append(ms)
            if base and name != "full1500":
                bce, bcn = wer.character_edits(refs[clip_id], base[clip_id][0])
                if ce / max(1, cn) > 0.5 and bce / max(1, bcn) <= 0.2:
                    catastrophic.append(clip_id)
        extra_cer = []
        for clip_id in extra:
            if base and clip_id in per:
                e, n = wer.character_edits(base[clip_id][0], per[clip_id][0])
                extra_cer.append(e / max(1, n))
        summary.append((name, 100.0 * errors / max(1, words), 100.0 * char_errors / max(1, chars), statistics.median(times),
                        sum(times) / len(times), catastrophic, extra_cer, words))
    with open(out / f"summary-{tag}.tsv", "w") as f:
        f.write("setting\twer_pct\tcer_pct\tmedian_ms\tmean_ms\tcatastrophic\textra_cer_vs_full\n")
        for name, w, c, med, mean, cat, ex, words in summary:
            f.write(f"{name}\t{w:.2f}\t{c:.2f}\t{med:.0f}\t{mean:.0f}\t{','.join(cat) or '-'}\t{','.join(f'{x:.3f}' for x in ex) or '-'}\n")
            print(f"{name:18s} WER {w:6.2f}  CER {c:6.2f}  median {med:6.0f} ms  mean {mean:6.0f} ms  catastrophic {cat or '-'}  ({words} words)")


def results_from_clips(path):
    results = {}
    for line in Path(path).read_text().splitlines()[1:]:
        setting, clip, _sec, ctx, ms, _w, _c, text = (line.split("\t") + [""])[:8]
        results.setdefault(setting, {})[clip] = (text, int(ms), int(ctx))
    return results


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="")
    ap.add_argument("--vad", default=str(ROOT / "build/stt-models/ggml-silero-v6.2.0.bin"))
    ap.add_argument("--library", default=str(ROOT / "build/stt-host/libnodellm-stt.so"))
    ap.add_argument("--corpus", default=str(ROOT / "build/stt-eval-20261221/corpus"))
    ap.add_argument("--out", default=str(ROOT / "build/stt-eval-20261221"))
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--reps", type=int, default=2)
    ap.add_argument("--tag", default="")
    ap.add_argument("--only", default="", help="comma separated setting names")
    ap.add_argument("--resummarize", default="", help="clips TSV of an earlier run: only recompute the summary")
    ap.add_argument("--extra", nargs="*", default=[], help="real recordings without reference: compared with the baseline text")
    args = ap.parse_args()
    corpus, out = Path(args.corpus), Path(args.out)
    rows = [line.rstrip("\n").split("\t") for line in (corpus / "manifest.tsv").read_text().splitlines()[1:]]
    refs = {r[0]: r[5] for r in rows}
    seconds = {r[0]: float(r[4]) for r in rows}
    excluded = implausible(rows)
    if args.resummarize:
        results = results_from_clips(args.resummarize)
        extra_ids = [k for k in next(iter(results.values())) if k not in refs]
        write_summary(out, args.tag or "resummary", results, refs, extra_ids, excluded)
        return
    clips = [(r[0], read_wav16k(corpus / r[1])) for r in rows]
    extra = [(Path(p).stem, read_wav16k(p)) for p in args.extra]
    lib = load_library(args.library)
    chosen = [s for s in SETTINGS if not args.only or s.name in args.only.split(",")]
    results = {}
    for setting in chosen:
        results[setting.name] = run_setting(lib, args.model, args.vad, args.threads, setting, clips + extra, args.reps)
        print("done", setting.name, file=sys.stderr)
    base = results.get("full1500")
    print("excluded from the aggregate (TTS failure):", sorted(excluded) or "none", file=sys.stderr)
    tag = args.tag or Path(args.model).stem
    with open(out / f"clips-{tag}.tsv", "w") as f:
        f.write("setting\tclip\tseconds\tctx\tms\twer\tcer\thypothesis\n")
        for name, per in results.items():
            for clip_id, (text, ms, ctx) in per.items():
                ref = refs.get(clip_id) or (base[clip_id][0] if base else "")
                a = wer.align_words(ref, text)
                ce, cn = wer.character_edits(ref, text)
                clip_wer = a.errors / max(1, a.reference_words)
                f.write(f"{name}\t{clip_id}\t{seconds.get(clip_id, 0):.2f}\t{ctx}\t{ms}\t{clip_wer:.3f}\t{ce / max(1, cn):.3f}\t{text}\n")
    write_summary(out, tag, results, refs, [c for c, _ in extra], excluded)


if __name__ == "__main__":
    main()

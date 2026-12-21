#!/usr/bin/env python3
"""Ranks the voices of the in-app TTS package by intelligibility (docs/speech.md, "Choosing the default voice").

Input: the clips and manifest.tsv written by TtsVoiceSweepKt (gateway/src/test/.../TtsVoiceSweep.kt) from tools/eval/tts-voice-sentences.tsv.
Each clip is transcribed with the project's host whisper library (build/stt-host/libnodellm-stt.so through ctypes, the app's Silero VAD and decoding,
language forced to the clip's language) and compared with the synthesized sentence: WER and CER after the normalization of tools/stt_wer_eval.py.
Also aggregates real-time factor and audio anomalies (clipping, silence, seconds per character outliers). Nothing is played; the metric is a
proxy for intelligibility, not naturalness.

    python3 -I tools/eval/tts-voice-pick.py --model build/stt-models/ggml-small-q8_0.bin [--clips DIR] [--out DIR] [--threads N]
"""
import argparse
import ctypes as C
import importlib.util
import statistics
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


wer = load("stt_wer_eval", ROOT / "tools" / "stt_wer_eval.py")
short = load("stt_short_eval", ROOT / "tools" / "eval" / "stt-short-eval.py")


def transcribe(lib, model, vad, threads, clips):
    err = C.create_string_buffer(256)
    handle = lib.nodellm_stt_load(str(model).encode(), threads, err, 256)
    if not handle:
        sys.exit("load failed: " + err.value.decode())
    options = short.Options(1, str(vad).encode(), 0.5, 250, 300, 200, 28.0, 0, 0, 0, 12.0, 0, 0)  # full encoder window, as the app for long text
    if lib.nodellm_stt_configure(handle, C.byref(options), err, 256) != 0:
        sys.exit("configure failed: " + err.value.decode())
    texts = {}
    try:
        for key, lang, pcm in clips:
            result = short.Result()
            status = lib.nodellm_stt_transcribe(handle, pcm.ctypes.data_as(C.POINTER(C.c_float)), len(pcm), lang.encode(), 0, threads, C.byref(result), err, 256)
            if status != 0:
                sys.exit("transcribe failed: " + err.value.decode())
            texts[key] = "".join(result.segments[i].text.decode("utf-8", "replace") for i in range(result.segment_count)).strip()
            lib.nodellm_stt_result_free(C.byref(result))
    finally:
        lib.nodellm_stt_free(handle)
    return texts


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--vad", default=str(ROOT / "build/stt-models/ggml-silero-v6.2.0.bin"))
    ap.add_argument("--library", default=str(ROOT / "build/stt-host/libnodellm-stt.so"))
    ap.add_argument("--clips", default=str(ROOT / "build/tts-voice-pick/wav"), help="folder with the WAVs and manifest.tsv of TtsVoiceSweepKt")
    ap.add_argument("--out", default="", help="where the TSV reports go (default: the parent of --clips)")
    ap.add_argument("--threads", type=int, default=4)
    args = ap.parse_args()
    clips_dir = Path(args.clips)
    out = Path(args.out) if args.out else clips_dir.parent
    header, *lines = (clips_dir / "manifest.tsv").read_text().splitlines()
    cols = header.split("\t")
    rows = [dict(zip(cols, line.split("\t"))) for line in lines]
    clips = [((r["voice_name"], r["id"]), r["lang"], short.read_wav16k(clips_dir / r["file"])) for r in rows]
    texts = transcribe(short.load_library(args.library), args.model, args.vad, args.threads, clips)

    stats = defaultdict(lambda: {"err": 0, "words": 0, "cerr": 0, "chars": 0, "rtf": [], "spc": [], "clipped": 0, "lead": [], "trail": [], "peak": [], "rms": []})
    with open(out / "clips.tsv", "w") as f:
        f.write("voice\tid\tlang\twer\tcer\treference\thypothesis\n")
        for r in rows:
            key, lang = (r["voice_name"], r["id"]), r["lang"]
            a = wer.align_words(r["text"], texts[key], lang)
            ce, cn = wer.character_edits(r["text"], texts[key], lang)
            s = stats[(r["voice_name"], lang)]
            s["err"] += a.errors; s["words"] += a.reference_words; s["cerr"] += ce; s["chars"] += cn
            s["rtf"].append(float(r["rtf"])); s["spc"].append(float(r["sec_per_char"])); s["clipped"] += int(r["clipped"])
            s["lead"].append(float(r["lead_silence_s"])); s["trail"].append(float(r["trail_silence_s"]))
            s["peak"].append(float(r["peak"])); s["rms"].append(float(r["rms"]))
            f.write(f"{r['voice_name']}\t{r['id']}\t{lang}\t{a.errors / max(1, a.reference_words):.3f}\t{ce / max(1, cn):.3f}\t{r['text']}\t{texts[key]}\n")

    langs = sorted({lang for _, lang in stats})
    voices = sorted({v for v, _ in stats})
    table = []
    for v in voices:
        row = {"voice": v}
        for lang in langs:
            s = stats[(v, lang)]
            row[lang] = (100.0 * s["err"] / max(1, s["words"]), 100.0 * s["cerr"] / max(1, s["chars"]))
        allr = [stats[(v, lang)] for lang in langs]
        row["rtf"] = statistics.median([x for s in allr for x in s["rtf"]])
        row["spc"] = statistics.median([x for s in allr for x in s["spc"]])
        row["clipped"] = sum(s["clipped"] for s in allr)
        row["peak"] = max(x for s in allr for x in s["peak"])
        row["rms"] = statistics.median([x for s in allr for x in s["rms"]])
        row["lead"] = max(x for s in allr for x in s["lead"]); row["trail"] = max(x for s in allr for x in s["trail"])
        table.append(row)
    primary = langs[0] if "it" not in langs else "it"
    table.sort(key=lambda r: (r[primary][0], r[primary][1]))
    with open(out / "summary.tsv", "w") as f:
        f.write("voice\t" + "\t".join(f"{lang}_wer\t{lang}_cer" for lang in langs) + "\trtf_median\tsec_per_char_median\tclipped_samples\tpeak_max\trms_median\tlead_max_s\ttrail_max_s\n")
        for r in table:
            f.write(r["voice"] + "\t" + "\t".join(f"{r[l][0]:.2f}\t{r[l][1]:.2f}" for l in langs)
                    + f"\t{r['rtf']:.3f}\t{r['spc']:.4f}\t{r['clipped']}\t{r['peak']:.3f}\t{r['rms']:.4f}\t{r['lead']:.2f}\t{r['trail']:.2f}\n")
            print(f"{r['voice']:3s} " + "  ".join(f"{l.upper()} WER {r[l][0]:5.2f} CER {r[l][1]:5.2f}" for l in langs)
                  + f"  RTF {r['rtf']:.2f}  s/char {r['spc']:.3f}  clipped {r['clipped']}  peak {r['peak']:.2f}  lead {r['lead']:.2f}s trail {r['trail']:.2f}s")


if __name__ == "__main__":
    main()

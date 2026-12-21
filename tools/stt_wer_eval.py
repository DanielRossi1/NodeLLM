#!/usr/bin/env python3
"""Word and character error rate for speech-to-text runs (stdlib only; no jiwer).

Usage:
  stt_wer_eval.py --manifest manifest.json --hypotheses hyp.json [--lang it|en] [--json]
  stt_wer_eval.py --selfcheck

Manifest: a JSON list of {"id": str, "wav": str, "kind": "speech"|"silence"|"noise", "reference": str}. "reference" is
the expected transcript; silence and noise clips use "" and count only for the hallucination rate. A relative "wav" path
is resolved against the manifest's folder.
Hypotheses: a JSON object {"<id>": "<transcript>"} or a list of {"id": str, "text": str}.

Normalization is applied identically to references and hypotheses: Unicode NFKC, lowercase, typographic apostrophes
become a space (l'uomo -> l uomo), every other non-letter/non-digit becomes a space, and integers 0-99 are spelled
out in the chosen language (Italian or English) so "3" and "tre" are the same word. Larger numbers stay digits.

Reports: WER = (S + D + I) / N over reference words, CER over characters of the normalized strings (spaces included),
and the hallucination rate: the share of silence or noise clips whose hypothesis is not empty after normalization.
"""
import argparse
import json
import os
import re
import sys
import unicodedata
from dataclasses import dataclass
from typing import Dict, List, Optional, Sequence, Tuple

KINDS = ("speech", "silence", "noise")
ITALIAN_UNITS = ["zero", "uno", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici",
                 "dodici", "tredici", "quattordici", "quindici", "sedici", "diciassette", "diciotto", "diciannove"]
ITALIAN_TENS = {2: "venti", 3: "trenta", 4: "quaranta", 5: "cinquanta", 6: "sessanta", 7: "settanta", 8: "ottanta", 9: "novanta"}
ENGLISH_UNITS = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                 "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"]
ENGLISH_TENS = {2: "twenty", 3: "thirty", 4: "forty", 5: "fifty", 6: "sixty", 7: "seventy", 8: "eighty", 9: "ninety"}


def spell_number(value: int, lang: str) -> str:
    """Cardinal 0-99 in Italian or English, joined as one word for Italian (ventitre) and two for English (twenty three)."""
    units = ITALIAN_UNITS if lang == "it" else ENGLISH_UNITS
    tens = ITALIAN_TENS if lang == "it" else ENGLISH_TENS
    if value < 20:
        return units[value]
    ten, unit = divmod(value, 10)
    if unit == 0:
        return tens[ten]
    if lang == "it":
        stem = tens[ten][:-1] if unit in (1, 8) else tens[ten]  # ventuno, ventotto, trentatre
        return stem + units[unit]
    return f"{tens[ten]} {units[unit]}"


def normalize(text: str, lang: str = "it") -> List[str]:
    text = unicodedata.normalize("NFKC", text).lower()
    text = re.sub(r"[\u2018\u2019\u02bc\u00b4`']", " ", text)
    text = re.sub(r"[^\w]|_", " ", text)
    words = []
    for token in text.split():
        if token.isdigit() and len(token) <= 2:
            words.extend(spell_number(int(token), lang).split())
        else:
            words.append(token)
    return words


@dataclass(frozen=True)
class Alignment:
    substitutions: int
    deletions: int
    insertions: int
    reference_words: int

    @property
    def errors(self) -> int:
        return self.substitutions + self.deletions + self.insertions


def edit_counts(reference: Sequence, hypothesis: Sequence) -> Tuple[int, int, int]:
    """Levenshtein alignment with S, D, I counts (ties prefer substitution, then deletion)."""
    n, m = len(reference), len(hypothesis)
    previous = [(j, 0, 0, j) for j in range(m + 1)]  # (cost, S, D, I) for the empty reference prefix
    for i in range(1, n + 1):
        current = [(i, 0, i, 0)]
        for j in range(1, m + 1):
            if reference[i - 1] == hypothesis[j - 1]:
                cost, s, d, ins = previous[j - 1]
                current.append((cost, s, d, ins))
                continue
            sub = previous[j - 1]
            dele = previous[j]
            ins = current[j - 1]
            options = [
                (sub[0] + 1, sub[1] + 1, sub[2], sub[3]),
                (dele[0] + 1, dele[1], dele[2] + 1, dele[3]),
                (ins[0] + 1, ins[1], ins[2], ins[3] + 1),
            ]
            current.append(min(options, key=lambda option: option[0]))
        previous = current
    _, substitutions, deletions, insertions = previous[m]
    return substitutions, deletions, insertions


def align_words(reference: str, hypothesis: str, lang: str = "it") -> Alignment:
    ref = normalize(reference, lang)
    hyp = normalize(hypothesis, lang)
    s, d, i = edit_counts(ref, hyp)
    return Alignment(s, d, i, len(ref))


def character_edits(reference: str, hypothesis: str, lang: str = "it") -> Tuple[int, int]:
    ref = " ".join(normalize(reference, lang))
    hyp = " ".join(normalize(hypothesis, lang))
    s, d, i = edit_counts(list(ref), list(hyp))
    return s + d + i, len(ref)


def rate(errors: int, total: int) -> Optional[float]:
    return None if total == 0 else errors / total


def evaluate(items: List[dict], hypotheses: Dict[str, str], lang: str = "it") -> dict:
    totals = {"substitutions": 0, "deletions": 0, "insertions": 0, "reference_words": 0,
              "char_errors": 0, "reference_chars": 0}
    by_kind: Dict[str, dict] = {kind: {"clips": 0, "hallucinated": 0} for kind in KINDS}
    per_clip = []
    for item in items:
        hypothesis = hypotheses.get(item["id"], "")
        kind = item["kind"]
        by_kind[kind]["clips"] += 1
        if kind == "speech":
            alignment = align_words(item["reference"], hypothesis, lang)
            chars, ref_chars = character_edits(item["reference"], hypothesis, lang)
            totals["substitutions"] += alignment.substitutions
            totals["deletions"] += alignment.deletions
            totals["insertions"] += alignment.insertions
            totals["reference_words"] += alignment.reference_words
            totals["char_errors"] += chars
            totals["reference_chars"] += ref_chars
            per_clip.append({"id": item["id"], "wer": rate(alignment.errors, alignment.reference_words),
                             "substitutions": alignment.substitutions, "deletions": alignment.deletions,
                             "insertions": alignment.insertions})
        elif normalize(hypothesis, lang):
            by_kind[kind]["hallucinated"] += 1
            per_clip.append({"id": item["id"], "kind": kind, "hallucinated_text": hypothesis})
    words = totals["reference_words"]
    errors = totals["substitutions"] + totals["deletions"] + totals["insertions"]
    silent = [k for k in ("silence", "noise") if by_kind[k]["clips"]]
    silent_clips = sum(by_kind[k]["clips"] for k in silent)
    silent_hallucinated = sum(by_kind[k]["hallucinated"] for k in silent)
    return {
        "language": lang,
        "speech_clips": by_kind["speech"]["clips"],
        "reference_words": words,
        "wer": rate(errors, words),
        "cer": rate(totals["char_errors"], totals["reference_chars"]),
        "substitutions": totals["substitutions"],
        "deletions": totals["deletions"],
        "insertions": totals["insertions"],
        "silence_clips": by_kind["silence"]["clips"],
        "noise_clips": by_kind["noise"]["clips"],
        "hallucination_rate": rate(silent_hallucinated, silent_clips),
        "per_clip": per_clip,
    }


def load_manifest(path: str) -> List[dict]:
    with open(path, encoding="utf-8") as handle:
        items = json.load(handle)
    if not isinstance(items, list) or not items:
        raise ValueError("manifest must be a non-empty JSON list")
    base = os.path.dirname(os.path.abspath(path))
    seen = set()
    for item in items:
        for key in ("id", "wav", "kind", "reference"):
            if key not in item:
                raise ValueError(f"manifest item missing {key}: {item}")
        if item["kind"] not in KINDS:
            raise ValueError(f"unknown kind {item['kind']!r} for {item['id']}")
        if item["kind"] != "speech" and item["reference"] != "":
            raise ValueError(f"{item['id']}: silence and noise clips have an empty reference")
        if item["id"] in seen:
            raise ValueError(f"duplicate id {item['id']}")
        seen.add(item["id"])
        wav = item["wav"] if os.path.isabs(item["wav"]) else os.path.join(base, item["wav"])
        if not os.path.isfile(wav):
            raise ValueError(f"missing wav for {item['id']}: {wav}")
    return items


def load_hypotheses(path: str) -> Dict[str, str]:
    with open(path, encoding="utf-8") as handle:
        data = json.load(handle)
    if isinstance(data, dict):
        return {str(key): str(value) for key, value in data.items()}
    if isinstance(data, list):
        return {str(item["id"]): str(item["text"]) for item in data}
    raise ValueError("hypotheses must be a JSON object or list")


def selfcheck() -> None:
    assert normalize("L'uomo, 3 volte!") == ["l", "uomo", "tre", "volte"]
    assert normalize("L’uomo, 3 volte!") == normalize("L'uomo, 3 volte!")
    assert normalize("I have 21 dogs", "en") == ["i", "have", "twenty", "one", "dogs"]
    assert normalize("ventuno cani 21", "it") == ["ventuno", "cani", "ventuno"]
    assert spell_number(28, "it") == "ventotto" and spell_number(33, "it") == "trentatre"
    assert spell_number(40, "it") == "quaranta" and spell_number(12, "en") == "twelve"
    assert normalize("1000 pieces") == ["1000", "pieces"]
    identical = align_words("ask not what your country", "ask not what your country")
    assert identical.errors == 0 and identical.reference_words == 5
    one_sub = align_words("ask not what your country", "ask not what you country")
    assert (one_sub.substitutions, one_sub.deletions, one_sub.insertions) == (1, 0, 0)
    deleted = align_words("a b c d", "a c d")
    assert (deleted.substitutions, deleted.deletions, deleted.insertions) == (0, 1, 0)
    inserted = align_words("a b", "a x b y")
    assert (inserted.substitutions, inserted.deletions, inserted.insertions) == (0, 0, 2)
    empty_hyp = align_words("uno due", "")
    assert empty_hyp.deletions == 2 and rate(empty_hyp.errors, empty_hyp.reference_words) == 1.0
    chars, total = character_edits("gatto", "gato")
    assert (chars, total) == (1, 5)
    items = [
        {"id": "s1", "wav": "a.wav", "kind": "speech", "reference": "ciao a tutti"},
        {"id": "s2", "wav": "b.wav", "kind": "speech", "reference": "grazie"},
        {"id": "q1", "wav": "c.wav", "kind": "silence", "reference": ""},
        {"id": "n1", "wav": "d.wav", "kind": "noise", "reference": ""},
    ]
    report = evaluate(items, {"s1": "Ciao a tutti!", "s2": "grazie mille", "q1": "", "n1": "Sottotitoli a cura di QTSS"})
    assert report["reference_words"] == 4 and report["insertions"] == 1 and report["substitutions"] == 0
    assert abs(report["wer"] - 0.25) < 1e-9
    assert report["hallucination_rate"] == 0.5
    print("stt_wer_eval selfcheck passed")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--manifest")
    parser.add_argument("--hypotheses")
    parser.add_argument("--lang", choices=("it", "en"), default="it")
    parser.add_argument("--json", action="store_true", help="print the report as JSON")
    parser.add_argument("--selfcheck", action="store_true")
    args = parser.parse_args(argv)
    if args.selfcheck:
        selfcheck()
        return 0
    if not args.manifest or not args.hypotheses:
        parser.error("--manifest and --hypotheses are required (or --selfcheck)")
    report = evaluate(load_manifest(args.manifest), load_hypotheses(args.hypotheses), args.lang)
    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        pct = lambda value: "n/a" if value is None else f"{100 * value:.2f}%"
        print(f"language={report['language']} speech_clips={report['speech_clips']} reference_words={report['reference_words']}")
        print(f"WER={pct(report['wer'])} CER={pct(report['cer'])} S={report['substitutions']} D={report['deletions']} I={report['insertions']}")
        print(f"silence_clips={report['silence_clips']} noise_clips={report['noise_clips']} hallucination_rate={pct(report['hallucination_rate'])}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

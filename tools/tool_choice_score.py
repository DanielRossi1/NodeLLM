"""Scoring for the tool-choice evaluation (see tool_choice_eval.py).

A run record is {"id": str, "calls": [tool names in order], "text_chars": int, "error": str|null}. The decision of a record is the
first decision tool it calls (search, fetch, ask, compute); with none it is "answer" when text was produced, and "error" when the
runner failed. A case with no record is counted as "missing" and is wrong.
"""
from collections import Counter

CLASSES = ["search", "ask", "answer", "compute", "fetch"]
TOOL_CLASS = {"web.search": "search", "web.fetch": "fetch", "user.ask": "ask",
              "code.run": "compute", "code.execute": "compute", "python.execute": "compute", "math.calc": "compute"}


def decision(record):
    """First decision tool in the call list; 'answer' when only text came back; 'error' when the runner failed."""
    if record.get("error"):
        return "error"
    for name in record.get("calls", []):
        if name in TOOL_CLASS:
            return TOOL_CLASS[name]
    return "answer"


def score(cases, records):
    """Per-class precision and recall, accuracy over the acceptable sets, confusion matrix and warnings."""
    by_id = {record["id"]: record for record in records}
    labels = CLASSES + ["error", "missing"]
    confusion = {expected: Counter() for expected in CLASSES}
    correct, rows, ask_with_text = 0, [], 0
    for case in cases:
        record = by_id.get(case["id"])
        predicted = decision(record) if record else "missing"
        confusion[case["expected"]][predicted] += 1
        ok = predicted in case["acceptable"]
        correct += ok
        if predicted == "ask" and record and record.get("text_chars", 0) > 0:
            ask_with_text += 1
        rows.append({"id": case["id"], "expected": case["expected"], "predicted": predicted, "ok": ok})
    per_class = {}
    for name in CLASSES:
        tp = sum(1 for r in rows if r["predicted"] == name and r["ok"] and r["expected"] == name)
        predicted_total = sum(1 for r in rows if r["predicted"] == name)
        expected_total = sum(1 for c in cases if c["expected"] == name)
        per_class[name] = {"precision": _ratio(tp, predicted_total), "recall": _ratio(tp, expected_total),
                           "predicted": predicted_total, "expected": expected_total}
    return {"total": len(cases), "correct": correct, "accuracy": _ratio(correct, len(cases)), "per_class": per_class,
            "confusion": {e: {p: confusion[e][p] for p in labels} for e in CLASSES}, "ask_with_text": ask_with_text,
            "missing": sum(1 for r in rows if r["predicted"] == "missing"), "rows": rows, "labels": labels}


def _ratio(part, whole):
    return None if whole == 0 else round(part / whole, 3)


def report(summary):
    lines = [f"cases={summary['total']} correct={summary['correct']} accuracy={summary['accuracy']} missing={summary['missing']} "
             f"ask_with_text={summary['ask_with_text']}", "", f"{'class':9s} {'precision':>9s} {'recall':>7s} {'pred':>5s} {'exp':>4s}"]
    for name, stats in summary["per_class"].items():
        lines.append(f"{name:9s} {_fmt(stats['precision']):>9s} {_fmt(stats['recall']):>7s} {stats['predicted']:5d} {stats['expected']:4d}")
    lines += ["", "confusion (rows expected, columns predicted):", "expected  " + " ".join(f"{p:>8s}" for p in summary["labels"])]
    for expected, row in summary["confusion"].items():
        lines.append(f"{expected:9s} " + " ".join(f"{row[p]:8d}" for p in summary["labels"]))
    return "\n".join(lines)


def _fmt(value):
    return "n/a" if value is None else f"{value:.3f}"

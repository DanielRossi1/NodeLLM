"""Tool-choice evaluation: does the model search, ask, answer, compute or fetch on the first step of each case?

Cases and tool schemas: tools/tool-choice-cases.json. Modes (exactly one):
  --replay RESULTS.json       score a recorded run
  --stub oracle|always-answer|always-search
                              score a deterministic stand-in (no model, no network); oracle must score 1.0
  --live                      call a chat-completions-compatible endpoint; needs TOOL_EVAL_BASE_URL and TOOL_EVAL_MODEL,
                              optional TOOL_EVAL_API_KEY and TOOL_EVAL_TIMEOUT_S. --system-file gives the system prompt text.
  --self-check                run tool_choice_selfcheck.py
Options: --schemas current|proposed, --out FILE (results JSON, written atomically), --min-accuracy X (exit 1 when lower).
Exit codes: 0 done, 1 accuracy below --min-accuracy or self-check failure, 2 usage or configuration error.
"""
import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from tool_choice_score import report, score  # noqa: E402

DATA = Path(__file__).resolve().parent / "tool-choice-cases.json"
STUB_TOOL = {"search": "web.search", "fetch": "web.fetch", "ask": "user.ask", "compute": "code.run"}


def load_data(path=DATA):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def stub_records(cases, kind):
    """Deterministic stand-ins: the oracle answers each case with its expected class; the others ignore the case."""
    records = []
    for case in cases:
        if kind == "oracle":
            calls = [STUB_TOOL[case["expected"]]] if case["expected"] in STUB_TOOL else []
        elif kind == "always-search":
            calls = ["web.search"]
        else:
            calls = []
        records.append({"id": case["id"], "calls": calls, "text_chars": 0 if calls else 12, "error": None})
    return records


def write_atomic(path, data):
    target = Path(path)
    temporary = target.with_name(target.name + ".tmp")
    temporary.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    os.replace(temporary, target)


def run_mode(args, data):
    cases, schemas = data["cases"], data["schemas"][args.schemas]
    if args.replay:
        saved = json.loads(Path(args.replay).read_text(encoding="utf-8"))
        return saved["records"], {"mode": "replay", "source": Path(args.replay).name, "schemas": args.schemas}
    if args.stub:
        return stub_records(cases, args.stub), {"mode": "stub", "stub": args.stub, "schemas": args.schemas}
    from tool_choice_live import run_live
    base_url, model = os.environ.get("TOOL_EVAL_BASE_URL", ""), os.environ.get("TOOL_EVAL_MODEL", "")
    if not base_url or not model:
        raise SystemExit("live mode needs TOOL_EVAL_BASE_URL and TOOL_EVAL_MODEL in the environment (no default endpoint)")
    system_text = Path(args.system_file).read_text(encoding="utf-8") if args.system_file else ""
    timeout_s = float(os.environ.get("TOOL_EVAL_TIMEOUT_S", "120"))
    records = run_live(cases, base_url, model, os.environ.get("TOOL_EVAL_API_KEY", ""), system_text, schemas, timeout_s)
    return records, {"mode": "live", "model": model, "schemas": args.schemas,
                     "system_sha256": hashlib.sha256(system_text.encode("utf-8")).hexdigest()}


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--replay")
    mode.add_argument("--stub", choices=["oracle", "always-answer", "always-search"])
    mode.add_argument("--live", action="store_true")
    mode.add_argument("--self-check", action="store_true")
    parser.add_argument("--schemas", choices=["current", "proposed"], default="current")
    parser.add_argument("--system-file")
    parser.add_argument("--out")
    parser.add_argument("--min-accuracy", type=float)
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(sys.argv[1:] if argv is None else argv)
    if args.self_check:
        from tool_choice_selfcheck import run_self_check
        return run_self_check()
    data = load_data()
    records, provenance = run_mode(args, data)
    summary = score(data["cases"], records)
    print(report(summary))
    if args.out:
        write_atomic(args.out, {"provenance": provenance, "records": records, "summary": {k: summary[k] for k in ("total", "correct", "accuracy", "missing")}})
    if args.min_accuracy is not None and (summary["accuracy"] or 0) < args.min_accuracy:
        print(f"accuracy {summary['accuracy']} below {args.min_accuracy}")
        return 1
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit as stop:
        if isinstance(stop.code, str):
            print(stop.code, file=sys.stderr)
            sys.exit(2)
        raise
    except (OSError, ValueError, KeyError) as error:
        print(f"tool_choice_eval: {error}", file=sys.stderr)
        sys.exit(2)

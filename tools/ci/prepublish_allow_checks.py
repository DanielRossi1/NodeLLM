"""Regression checks for the prepublish allowlist and the scanner's line findings.

Test strings are split so this file does not match the scanner's own patterns.
"""
import json
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from prepublish_allow import Allowlist, is_self_exempt, load_allowlist  # noqa: E402
from prepublish_scan import COMPILED, scan_text  # noqa: E402

RULES = {"secret-assignment", "email-address", "ai-trace", "sensitive-file-name"}
REASON = "Reviewed test entry that explains why the finding is harmless."
AT = chr(64)


def write_allowlist(directory: str, entries: object) -> Path:
    path = Path(directory) / "allow.json"
    path.write_text(json.dumps({"version": 1, "entries": entries}), encoding="utf-8")
    return path


def load(entries: object) -> list:
    with tempfile.TemporaryDirectory() as directory:
        return load_allowlist(write_allowlist(directory, entries), RULES)


def expect_rejected(entries: object, label: str) -> None:
    try:
        load(entries)
    except ValueError:
        return
    raise AssertionError(f"allowlist accepted an invalid entry: {label}")


def check_validation() -> None:
    good = {"path": "a/b.txt", "rule": "email-address", "reason": REASON}
    assert len(load([good])) == 1
    expect_rejected([{**good, "path": "a/*.txt"}], "wildcard path")
    expect_rejected([{**good, "path": "/abs.txt"}], "absolute path")
    expect_rejected([{**good, "path": "../up.txt"}], "parent traversal")
    expect_rejected([{**good, "rule": "all-rules"}], "unknown rule")
    expect_rejected([{"path": "a/b.txt", "rule": "email-address"}], "missing reason")
    expect_rejected([{**good, "reason": "too short"}], "reason too short")
    expect_rejected([{**good, "note": "extra"}], "unknown key")
    expect_rejected([{**good, "contains": 3}], "non-string contains")
    expect_rejected(["not an object"], "non-object entry")
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "allow.json"
        path.write_text(json.dumps({"version": 2, "entries": []}), encoding="utf-8")
        try:
            load_allowlist(path, RULES)
        except ValueError:
            pass
        else:
            raise AssertionError("allowlist accepted an unsupported version")


def check_matching() -> None:
    entries = load([
        {"path": "a/b.txt", "rule": "email-address", "reason": REASON},
        {"path": "a/c.txt", "rule": "ai-trace", "contains": "/api/x", "reason": REASON},
    ])
    allowlist = Allowlist(entries)
    assert allowlist.match("a/b.txt", "email-address", 3, "any line") is not None
    assert allowlist.match("a/b.txt", "secret-assignment", 3, "any line") is None
    assert allowlist.match("a/c.txt", "ai-trace", 5, "call /api/x here") is not None
    assert allowlist.match("a/c.txt", "ai-trace", 5, "no match here") is None
    assert allowlist.match("a/c.txt", "ai-trace", 0, "/api/x") is None
    stale = [entry.path for entry in allowlist.unused()]
    assert stale == [], f"matched entries reported stale: {stale}"
    unused = Allowlist(entries)
    assert [entry.path for entry in unused.unused()] == ["a/b.txt", "a/c.txt"]


def check_scanner_lines() -> None:
    findings: list = []
    scan_text("f.txt", "first line\nmail x" + AT + "y.cc and z" + AT + "w.dd\nlast\n", findings, COMPILED)
    assert findings == [("f.txt", 2, "email-address", "mail x" + AT + "y.cc and z" + AT + "w.dd")], findings
    findings = []
    scan_text("g.txt", "to" + "ken = abcdefghijklmnopqrstu\n", findings, COMPILED)
    assert [(line, kind) for _, line, kind, _ in findings] == [(1, "secret-assignment")], findings


def check_self_exemption() -> None:
    assert is_self_exempt("tools/ci/prepublish-allow.json", "ai-trace")
    assert not is_self_exempt("tools/ci/prepublish-allow.json", "email-address")
    assert not is_self_exempt("tools/ci/other.json", "ai-trace")


def main() -> int:
    check_validation()
    check_matching()
    check_scanner_lines()
    check_self_exemption()
    print("prepublish allowlist checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())

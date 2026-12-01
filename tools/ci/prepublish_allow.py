"""Reviewed allowlist for prepublish_scan.py.

Each entry names one exact repository path and one scanner rule, with a written reason. The optional
`contains` must occur in the matched line; without it the entry covers every finding of that rule in
that path. File-level findings (no line) match only entries without `contains`. Wildcards are refused,
and an entry that matches nothing is stale and fails the scan. The allowlist file itself is exempt from the
ai-trace rule, because its entries must name those terms.
"""
import json
from dataclasses import dataclass
from pathlib import Path

ALLOWLIST_PATH = "tools/ci/prepublish-allow.json"
MIN_REASON_LENGTH = 20
ENTRY_KEYS = {"path", "rule", "reason", "contains"}
REQUIRED_KEYS = {"path", "rule", "reason"}
WILDCARD_CHARS = set("*?[]")
SELF_EXEMPT_RULES = {ALLOWLIST_PATH: {"ai-trace"}}  # the reviewed entries must name the terms they allow


@dataclass(frozen=True)
class AllowEntry:
    path: str
    rule: str
    reason: str
    contains: str


def is_self_exempt(rel: str, rule: str) -> bool:
    return rule in SELF_EXEMPT_RULES.get(rel, set())


def _parse_entry(index: int, raw: object, known_rules: set[str]) -> AllowEntry:
    if not isinstance(raw, dict) or not REQUIRED_KEYS <= set(raw) or not set(raw) <= ENTRY_KEYS:
        raise ValueError(f"entry {index}: needs path, rule and reason, with optional contains only")
    values = {key: raw.get(key, "") for key in ENTRY_KEYS}
    if not all(isinstance(value, str) for value in values.values()):
        raise ValueError(f"entry {index}: all fields must be strings")
    path = values["path"]
    if not path or path.startswith("/") or ".." in path.split("/") or WILDCARD_CHARS & set(path):
        raise ValueError(f"entry {index}: path must be an exact repository-relative path without wildcards")
    if values["rule"] not in known_rules:
        raise ValueError(f"entry {index}: unknown rule {values['rule']!r}")
    if len(values["reason"].strip()) < MIN_REASON_LENGTH:
        raise ValueError(f"entry {index}: the reason must explain why the finding is not a leak")
    return AllowEntry(path, values["rule"], values["reason"].strip(), values["contains"])


def load_allowlist(path: Path, known_rules: set[str]) -> list[AllowEntry]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or data.get("version") != 1 or not isinstance(data.get("entries"), list):
        raise ValueError('allowlist must be {"version": 1, "entries": [...]}')
    return [_parse_entry(index, raw, known_rules) for index, raw in enumerate(data["entries"], start=1)]


class Allowlist:
    def __init__(self, entries: list[AllowEntry]) -> None:
        self._entries = entries
        self._used: set[int] = set()

    def match(self, rel: str, rule: str, line_number: int, line: str) -> AllowEntry | None:
        """Return the first matching entry. Every matching entry counts as used, so none is reported stale."""
        first: AllowEntry | None = None
        for index, entry in enumerate(self._entries):
            if entry.path != rel or entry.rule != rule:
                continue
            if entry.contains and (line_number == 0 or entry.contains not in line):
                continue
            self._used.add(index)
            if first is None:
                first = entry
        return first

    def unused(self) -> list[AllowEntry]:
        return [entry for index, entry in enumerate(self._entries) if index not in self._used]

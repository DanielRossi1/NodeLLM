"""Module boundary ratchet for the core and gateway Kotlin main sources.

Rules (imports only; comments, KDoc and string literals are ignored):
- Forbidden always, no allowlist: android.*, nodellm.android.* and
  nodellm.host.* imports from core or gateway; nodellm.gateway.* imports from core.
- Ratcheted: platform and I/O imports (java.io.File, java.io.*, java.net.*,
  java.nio.file.*) are allowed only where tools/boundary-allowlist.json lists
  the exact import for that exact file. The set must match: an unlisted import
  fails, and a listed import that no longer exists fails as stale, so the list
  only shrinks.

Regenerate the allowlist only to remove entries as ports land:
    python3 -I -B tools/boundary_checks.py --update
"""

from __future__ import annotations

import json
import os
import re
import sys
from dataclasses import dataclass
from pathlib import Path

MODULE_ROOTS: tuple[str, ...] = ("core", "gateway")
SOURCE_SUBDIR = Path("src") / "main"
ALLOWLIST_RELATIVE = Path("tools") / "boundary-allowlist.json"
IMPORT_LINE = re.compile(r"^\s*import\s+([A-Za-z_][\w.]*(?:\.\*)?)(?:\s+as\s+\w+)?\s*;?\s*$")
RATCHET_EXACT: frozenset[str] = frozenset({"java.io.File", "java.io.*"})
RATCHET_PREFIXES: tuple[str, ...] = ("java.net", "java.nio.file")
ALWAYS_FORBIDDEN_PREFIXES: tuple[str, ...] = ("android", "nodellm.android", "nodellm.host")


@dataclass(frozen=True)
class ImportHit:
    path: str
    line: int
    name: str


class LayoutError(Exception):
    """The repository does not have the expected module source layout."""


def under(name: str, prefix: str) -> bool:
    return name == prefix or name.startswith(prefix + ".")


def is_ratcheted(name: str) -> bool:
    return name in RATCHET_EXACT or any(under(name, prefix) for prefix in RATCHET_PREFIXES)


def forbidden_reason(module: str, name: str) -> str | None:
    for prefix in ALWAYS_FORBIDDEN_PREFIXES:
        if under(name, prefix):
            return f"{module} must not import the platform layer ({prefix})"
    if module == "core" and under(name, "nodellm.gateway"):
        return "core must not import nodellm.gateway"
    return None


def _blank(segment: str) -> str:
    return "".join("\n" if char == "\n" else " " for char in segment)


def _block_comment_end(text: str, start: int) -> int:
    """Kotlin block comments nest; returns the index just past the matching close."""
    depth, index = 1, start + 2
    while index < len(text) and depth:
        if text.startswith("/*", index):
            depth, index = depth + 1, index + 2
        elif text.startswith("*/", index):
            depth, index = depth - 1, index + 2
        else:
            index += 1
    return index


def _quoted_end(text: str, start: int, quote: str) -> int:
    """End of a single-line string or char literal that starts at start."""
    index = start + 1
    while index < len(text) and text[index] not in (quote, "\n"):
        index += 2 if text[index] == "\\" else 1
    if index < len(text) and text[index] == quote:
        return index + 1
    return min(index, len(text))


def blank_non_code(text: str) -> str:
    """Replaces comments and literals with spaces, keeping newlines so line numbers hold."""
    parts: list[str] = []
    index = 0
    while index < len(text):
        if text.startswith("//", index):
            end = text.find("\n", index)
            end = len(text) if end < 0 else end
        elif text.startswith("/*", index):
            end = _block_comment_end(text, index)
        elif text.startswith('"""', index):
            close = text.find('"""', index + 3)
            end = len(text) if close < 0 else close + 3
        elif text[index] in ('"', "'"):
            end = _quoted_end(text, index, text[index])
        else:
            parts.append(text[index])
            index += 1
            continue
        parts.append(_blank(text[index:end]))
        index = end
    return "".join(parts)


def import_hits(relative_path: str, text: str) -> list[ImportHit]:
    hits: list[ImportHit] = []
    for number, line in enumerate(blank_non_code(text).split("\n"), start=1):
        match = IMPORT_LINE.match(line)
        if match:
            hits.append(ImportHit(relative_path, number, match.group(1)))
    return hits


def kotlin_sources(root: Path) -> list[tuple[str, str]]:
    """Returns (module, repository-relative posix path) for every main Kotlin file."""
    found: list[tuple[str, str]] = []
    for module in MODULE_ROOTS:
        base = root / module / SOURCE_SUBDIR
        if not base.is_dir():
            raise LayoutError(f"missing source directory {module}/src/main under {root}")
        for source in sorted(base.rglob("*.kt")):
            found.append((module, source.relative_to(root).as_posix()))
    return found


@dataclass
class TreeScan:
    forbidden: list[str]
    ratcheted: dict[str, dict[str, int]]


def scan_tree(root: Path) -> TreeScan:
    forbidden: list[str] = []
    ratcheted: dict[str, dict[str, int]] = {}
    for module, relative in kotlin_sources(root):
        text = (root / relative).read_text(encoding="utf-8")
        for hit in import_hits(relative, text):
            reason = forbidden_reason(module, hit.name)
            if reason:
                forbidden.append(f"{relative}:{hit.line}: forbidden import {hit.name}: {reason}")
            if is_ratcheted(hit.name):
                ratcheted.setdefault(relative, {}).setdefault(hit.name, hit.line)
    return TreeScan(forbidden, ratcheted)


def load_allowlist(root: Path) -> dict[str, list[str]]:
    path = root / ALLOWLIST_RELATIVE
    if not path.exists():
        return {}
    data = json.loads(path.read_text(encoding="utf-8"))
    files = data.get("files") if isinstance(data, dict) else None
    if not isinstance(files, dict) or not all(
        isinstance(names, list) and all(isinstance(name, str) for name in names) for names in files.values()
    ):
        raise LayoutError(f"{ALLOWLIST_RELATIVE} must be an object with a 'files' map of import lists")
    return {path_key: sorted(names) for path_key, names in files.items()}


def ratchet_problems(root: Path, scan: TreeScan) -> list[str]:
    allowed = load_allowlist(root)
    problems: list[str] = []
    for relative, imports in sorted(scan.ratcheted.items()):
        for name, line in sorted(imports.items(), key=lambda item: item[1]):
            if name not in allowed.get(relative, []):
                problems.append(
                    f"{relative}:{line}: platform/I-O import {name} is not in {ALLOWLIST_RELATIVE}; "
                    "move the code behind an adapter instead of adding an entry"
                )
    for relative, names in sorted(allowed.items()):
        present = scan.ratcheted.get(relative, {})
        for name in names:
            if name not in present:
                problems.append(
                    f"{ALLOWLIST_RELATIVE}: stale entry {relative} {name}; the import is gone, "
                    "remove the entry (--update)"
                )
    return problems


def evaluate(root: Path) -> list[str]:
    """All boundary problems for the tree at root; empty when the boundary holds."""
    scan = scan_tree(root)
    return scan.forbidden + ratchet_problems(root, scan)


def summary_line(scan: TreeScan) -> str:
    total = sum(len(imports) for imports in scan.ratcheted.values())
    return f"boundary: {total} allowed platform imports remaining in {len(scan.ratcheted)} files"


def update_allowlist(root: Path) -> tuple[list[str], str]:
    """Rewrites the allowlist from the current tree. Refuses while forbidden imports exist."""
    scan = scan_tree(root)
    if scan.forbidden:
        return scan.forbidden, ""
    previous = load_allowlist(root)
    current = {relative: sorted(names) for relative, names in scan.ratcheted.items()}
    added = sum(len(set(names) - set(previous.get(relative, []))) for relative, names in current.items())
    removed = sum(len(set(names) - set(current.get(relative, []))) for relative, names in previous.items())
    target = root / ALLOWLIST_RELATIVE
    if added and target.exists():
        return [f"boundary: refusing to add {added} entries to {ALLOWLIST_RELATIVE}; the list only shrinks, "
                "so remove the new platform import instead"], ""
    payload = json.dumps({"version": 1, "files": dict(sorted(current.items()))}, indent=2) + "\n"
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_suffix(".json.tmp")
    temporary.write_text(payload, encoding="utf-8")
    os.replace(temporary, target)
    return [], f"{summary_line(scan)}; allowlist entries added {added}, removed {removed}"


def repository_root() -> Path:
    return Path(__file__).resolve().parent.parent


def main(argv: list[str]) -> int:
    root = repository_root()
    try:
        if argv == ["--update"]:
            errors, note = update_allowlist(root)
            if errors:
                print("\n".join(errors), file=sys.stderr)
                print("boundary: --update FAILED; allowlist unchanged", file=sys.stderr)
                return 1
            print(note)
            return 0
        if argv:
            print("usage: boundary_checks.py [--update]", file=sys.stderr)
            return 2
        scan = scan_tree(root)
        problems = scan.forbidden + ratchet_problems(root, scan)
    except (LayoutError, OSError, json.JSONDecodeError) as error:
        print(f"boundary: ERROR {error}", file=sys.stderr)
        return 1
    if problems:
        print("\n".join(problems), file=sys.stderr)
        print(f"boundary: FAILED with {len(problems)} problem(s)", file=sys.stderr)
        return 1
    print(summary_line(scan))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

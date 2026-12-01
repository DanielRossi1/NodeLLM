"""Lists the files a `git add .` would take, emulating .gitignore without git (the repo is not a git checkout).

Supported: comments, blank lines, `!` negation (last match wins), trailing `/` (directory only), patterns
with an inner `/` (anchored to the .gitignore directory), `*`, `?`, `[...]`, and `**`. Nested .gitignore files
apply below their directory. Ignored directories are pruned, as git does, so negations cannot re-include them.
"""
import os
import re
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Rule:
    base: str
    regex: re.Pattern
    anchored: bool
    dir_only: bool
    negate: bool


def glob_to_regex(pattern: str) -> str:
    out, i = [], 0
    while i < len(pattern):
        c = pattern[i]
        if pattern.startswith("**", i):
            if i + 2 < len(pattern) and pattern[i + 2] == "/":
                out.append("(?:.*/)?"); i += 3; continue
            out.append(".*"); i += 2; continue
        if c == "*":
            out.append("[^/]*")
        elif c == "?":
            out.append("[^/]")
        elif c == "[":
            end = pattern.find("]", i + 1)
            if end == -1:
                out.append(re.escape(c))
            else:
                out.append("[" + pattern[i + 1:end].replace("\\", "\\\\") + "]"); i = end + 1; continue
        else:
            out.append(re.escape(c))
        i += 1
    return "".join(out)


def parse_rules(text: str, base: str) -> list[Rule]:
    rules = []
    for raw in text.splitlines():
        line = raw.rstrip()
        if not line or line.startswith("#"):
            continue
        negate = line.startswith("!")
        if negate:
            line = line[1:]
        dir_only = line.endswith("/")
        line = line.rstrip("/")
        anchored = "/" in line
        line = line.lstrip("/")
        if not line:
            continue
        rules.append(Rule(base, re.compile("^" + glob_to_regex(line) + "$"), anchored, dir_only, negate))
    return rules


def is_ignored(rules: list[Rule], rel: str, is_dir: bool) -> bool:
    ignored = False
    for rule in rules:
        if rule.dir_only and not is_dir:
            continue
        prefix = rule.base + "/" if rule.base else ""
        if not rel.startswith(prefix):
            continue
        local = rel[len(prefix):]
        target = local if rule.anchored else local.rsplit("/", 1)[-1]
        if rule.regex.match(target):
            ignored = not rule.negate
    return ignored


EXTRA_EXCLUDE_PATH = "vault/git-info-exclude.txt"  # local, not published: the entries git would read from .git/info/exclude


def list_committable(root: Path) -> list[str]:
    """Returns sorted POSIX paths (relative to root) of files not ignored by any .gitignore or by EXTRA_EXCLUDE_PATH."""
    files: list[str] = []

    def walk(directory: Path, rel: str, rules: list[Rule]) -> None:
        ignore_file = directory / ".gitignore"
        if ignore_file.is_file():
            rules = rules + parse_rules(ignore_file.read_text(encoding="utf-8", errors="replace"), rel)
        for entry in sorted(os.scandir(directory), key=lambda e: e.name):
            if entry.name == ".git":
                continue
            child_rel = f"{rel}/{entry.name}" if rel else entry.name
            is_dir = entry.is_dir(follow_symlinks=False)
            if is_ignored(rules, child_rel, is_dir):
                continue
            if is_dir:
                walk(Path(entry.path), child_rel, rules)
            else:
                files.append(child_rel)

    extra = root / EXTRA_EXCLUDE_PATH
    local_rules = parse_rules(extra.read_text(encoding="utf-8", errors="replace"), "") if extra.is_file() else []
    walk(root, "", local_rules)
    return files

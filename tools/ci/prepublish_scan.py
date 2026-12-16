"""Pre-publish scan over the files that would be committed. Reports file:line and finding type only.

Findings matched by the reviewed allowlist (prepublish_allow.py) are listed separately with their reason
and do not fail the scan. Unallowed findings and stale allowlist entries exit 1; a bad allowlist exits 2.

With --history, every blob reachable from any ref is scanned with the same rules and no allowlist: the report holds
counts and paths only, and any hit exits 1.
"""
import argparse
import bisect
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from gitignore_walk import list_committable  # noqa: E402
from prepublish_history import history_blobs  # noqa: E402
from prepublish_allow import ALLOWLIST_PATH, Allowlist, is_self_exempt, load_allowlist  # noqa: E402

LARGE_BYTES = 50 * 1024 * 1024
CONTENT_PATTERNS = {
    "private-key": r"-----BEGIN (?:RSA |EC |OPENSSH |DSA |PGP |ENCRYPTED )?PRIVATE KEY",
    "github-token": r"gh[pousr]_[A-Za-z0-9]{30,}",
    "github-fine-grained-pat": r"github_pat_[A-Za-z0-9_]{20,}",
    "slack-token": r"xox[abposr]-[A-Za-z0-9-]{10,}",
    "jwt": r"eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{5,}",
    # Placeholder words are skipped: a token containing example, xxxx, placeholder, dummy or redacted is documentation.
    "bearer-token": r"[Bb]earer\s+(?![^\s\"'<>]*(?i:example|xxxx|placeholder|dummy|redacted))[A-Za-z0-9._~+/=-]{20,}",
    "huggingface-token": r"hf_[A-Za-z0-9]{30,}",
    "api-key-sk": r"sk-(?:ant-|proj-)?[A-Za-z0-9_-]{20,}",
    "aws-access-key": r"AKIA[0-9A-Z]{16}",
    "google-api-key": r"AIza[0-9A-Za-z_-]{35}",
    "brave-search-key": r"BSA[A-Za-z0-9_-]{20,}",
    "secret-assignment": r"(?i)(?:api[_-]?key|secret|token|passw(?:or)?d)\s*[:=]\s*[\"']?[A-Za-z0-9/+_.-]{16,}",
    "email-address": r"(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}",
    "device-serial": r"\bR5[0-9A-Z]{8,10}\b",
    "home-path": r"/home/[A-Za-z0-9._-]+",
    "lan-address": r"\b(?:192\.168|10)\.\d{1,3}\.\d{1,3}\b",
}
FILE_RULES = ("large-file-over-50MB", "model-weights-or-binary-model", "sensitive-file-name")
SENSITIVE_NAMES = re.compile(r"(?:\.keystore|\.jks|\.p12|\.pfx|\.pem|\.key|\.bak)$|(?:^|/)(?:\.env(?:\.[^/]*)?|id_rsa|[^/]*backup[^/]*)$", re.I)
MODEL_SUFFIXES = (".gguf", ".safetensors", ".ggml", ".task", ".tflite", ".onnx", ".bin")
UNPUBLISHED_DIR = "chat/"  # internal exchange directory: its files must never be listed as committable
AI_TERMS_PATH = "vault/prepublish-ai-terms.txt"  # local only, never published; the rule is skipped when absent
COMPILED = {name: re.compile(pattern) for name, pattern in CONTENT_PATTERNS.items()}


def load_ai_terms(root: Path) -> re.Pattern | None:
    """One case-insensitive alternation of the terms in AI_TERMS_PATH, or None when that file is absent."""
    path = root / AI_TERMS_PATH
    if not path.is_file():
        print(f"prepublish-scan: ai-trace check skipped, {AI_TERMS_PATH} is absent")
        return None
    terms = [line.strip() for line in path.read_text(encoding="utf-8").splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    return re.compile("|".join(f"(?:{term})" for term in terms), re.IGNORECASE)
Finding = tuple[str, int, str, str]  # file, line (0 = file level), rule, matched line (never printed)


def is_binary(data: bytes) -> bool:
    return b"\x00" in data[:8192]


def name_findings(rel: str, size: int, findings: list[Finding], ai_terms: re.Pattern | None) -> None:
    """File-level rules: size, model-weight suffixes, sensitive names and (when configured) AI-trace names."""
    if (ai_terms and ai_terms.search(rel)) or rel.startswith(UNPUBLISHED_DIR):  # file names are checked too
        findings.append((rel, 0, "ai-trace", ""))
    if size > LARGE_BYTES:
        findings.append((rel, 0, "large-file-over-50MB", ""))
    if rel.lower().endswith(MODEL_SUFFIXES):
        findings.append((rel, 0, "model-weights-or-binary-model", ""))
    if SENSITIVE_NAMES.search(rel):
        findings.append((rel, 0, "sensitive-file-name", ""))


def scan_file(root: Path, rel: str, findings: list[Finding], patterns: dict[str, re.Pattern],
              ai_terms: re.Pattern | None) -> None:
    path = root / rel
    size = path.stat().st_size
    name_findings(rel, size, findings, ai_terms)
    if size > LARGE_BYTES or size == 0:
        return
    data = path.read_bytes()
    if not is_binary(data):
        scan_text(rel, data.decode("utf-8", errors="replace"), findings, patterns)


def scan_text(rel: str, text: str, findings: list[Finding], patterns: dict[str, re.Pattern]) -> None:
    """One finding per rule and line. Patterns run over the whole text, which is much faster than per line."""
    newlines = [match.start() for match in re.finditer("\n", text)]
    for kind, pattern in patterns.items():
        reported: set[int] = set()
        for match in pattern.finditer(text):
            index = bisect.bisect_right(newlines, match.start())
            if index in reported:
                continue
            reported.add(index)
            start = newlines[index - 1] + 1 if index else 0
            end = newlines[index] if index < len(newlines) else len(text)
            findings.append((rel, index + 1, kind, text[start:end]))


def write_report(output: Path, files: list[str], unallowed: list[Finding], allowed: list[tuple[Finding, str]],
                 stale: list[str]) -> None:
    counts = Counter(kind for _, _, kind, _ in unallowed)
    lines = ["# Pre-publish scan (simulated .gitignore)", "",
             f"Files that would be committed: {len(files)}. Unallowed findings: {len(unallowed)}. "
             f"Allowlisted findings: {len(allowed)}. Stale allowlist entries: {len(stale)}.",
             "Only file, line and finding type are shown; matched text is never printed.", "",
             "## Unallowed findings by type", "", "| Type | Count |", "| --- | --- |"]
    lines += [f"| {kind} | {count} |" for kind, count in sorted(counts.items())]
    lines += ["", "## Unallowed findings", "", "| File | Line | Type |", "| --- | --- | --- |"]
    lines += [f"| {rel} | {number or '-'} | {kind} |" for rel, number, kind, _ in unallowed]
    lines += ["", "## Allowlisted findings", "", "| File | Line | Type | Reason |", "| --- | --- | --- | --- |"]
    lines += [f"| {rel} | {number or '-'} | {kind} | {reason} |" for (rel, number, kind, _), reason in allowed]
    lines += ["", "## Stale allowlist entries", ""] + [f"- {entry}" for entry in stale] + [""]
    lines += ["## Files that would be committed", "", "<details><summary>List</summary>", ""]
    lines += [f"- {rel}" for rel in files] + ["", "</details>", ""]
    output.write_text("\n".join(lines), encoding="utf-8")


def write_history_report(output: Path, blobs: int, hits: list[Finding]) -> None:
    counts = Counter(kind for _, _, kind, _ in hits)
    lines = ["# Pre-publish history scan", "",
             f"Blobs scanned: {blobs}. Hits: {len(hits)}.",
             "Values are never printed: only path, line and finding type.", "",
             "## Hits by type", "", "| Type | Count |", "| --- | --- |"]
    lines += [f"| {kind} | {count} |" for kind, count in sorted(counts.items())]
    lines += ["", "## Hits", "", "| Path | Line | Type |", "| --- | --- | --- |"]
    lines += [f"| {rel} | {number or '-'} | {kind} |" for rel, number, kind, _ in hits] + [""]
    output.write_text("\n".join(lines), encoding="utf-8")


def run_history(root: Path, output: Path, ai_terms: re.Pattern | None) -> int:
    patterns = dict(COMPILED, **({"ai-trace": ai_terms} if ai_terms else {}))
    hits: list[Finding] = []
    blob_count = 0
    for rel, data in history_blobs(root, LARGE_BYTES):
        blob_count += 1
        name_findings(rel, len(data), hits, ai_terms)
        if not is_binary(data):
            scan_text(rel, data.decode("utf-8", errors="replace"), hits, patterns)
    write_history_report(output, blob_count, hits)
    print(f"prepublish-scan --history: {blob_count} blobs, {len(hits)} hits (values not printed) -> {output}")
    return 1 if hits else 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("root", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--history", action="store_true", help="scan every blob reachable from any git ref")
    arguments = parser.parse_args()
    root = arguments.root.resolve()
    output = arguments.output
    ai_terms = load_ai_terms(root)
    if arguments.history:
        return run_history(root, output, ai_terms)
    files = list_committable(root)
    patterns = dict(COMPILED, **({"ai-trace": ai_terms} if ai_terms else {}))
    findings: list[Finding] = []
    for rel in files:
        scan_file(root, rel, findings, patterns, ai_terms)
    known_rules = set(CONTENT_PATTERNS) | {"ai-trace"} | set(FILE_RULES)
    try:
        allowlist = Allowlist(load_allowlist(root / ALLOWLIST_PATH, known_rules))
    except (OSError, ValueError) as error:
        print(f"prepublish-scan: invalid allowlist {ALLOWLIST_PATH}: {error}", file=sys.stderr)
        return 2
    unallowed: list[Finding] = []
    allowed: list[tuple[Finding, str]] = []
    for finding in findings:
        rel, number, kind, text = finding
        if is_self_exempt(rel, kind):
            continue
        entry = allowlist.match(rel, kind, number, text)
        if entry is None:
            unallowed.append(finding)
        else:
            allowed.append((finding, entry.reason))
    stale = [f"{entry.path} [{entry.rule}]" for entry in allowlist.unused()
             if ai_terms is not None or entry.rule != "ai-trace"]
    write_report(output, files, unallowed, allowed, stale)
    print(f"prepublish-scan: {len(files)} files, {len(unallowed)} unallowed, {len(allowed)} allowlisted, "
          f"{len(stale)} stale -> {output}")
    return 1 if unallowed or stale else 0


if __name__ == "__main__":
    sys.exit(main())

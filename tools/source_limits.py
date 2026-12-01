"""Check source size without modifying files outside this repository."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXTENSIONS = {".kt", ".js", ".css", ".html", ".py", ".sh", ".kts", ".cpp", ".hpp", ".xml"}
failures = []
for directory in ("core", "gateway", "host", "native", "web", "tools", "android"):
    for path in (ROOT / directory).rglob("*"):
        if path.is_file() and path.suffix in EXTENSIONS and not {"build", ".gradle"}.intersection(path.relative_to(ROOT).parts):
            count = len(path.read_text().splitlines())
            if count > 150:
                failures.append(f"{path.relative_to(ROOT)}: {count} lines")
if failures:
    raise SystemExit("Source limit exceeded:\n" + "\n".join(failures))
print("Source limits passed: all source files <= 150 lines")

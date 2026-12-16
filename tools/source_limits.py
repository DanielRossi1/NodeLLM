"""Design review list for source files. Report only: always exits 0.

Lists source files longer than REVIEW_LINES, largest first, as a design signal.
Length is not a failure: a very long file is reviewed for cohesion and may be
restructured into cohesive modules, but it is never split only to reduce lines.
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIRECTORIES = ("core", "gateway", "host", "native", "web", "tools", "android")
EXTENSIONS = {".kt", ".js", ".css", ".html", ".py", ".sh", ".kts", ".cpp", ".hpp", ".xml"}
REVIEW_LINES = 150


def source_files(root: Path) -> list[Path]:
    return [
        path
        for directory in DIRECTORIES
        for path in (root / directory).rglob("*")
        if path.is_file()
        and path.suffix in EXTENSIONS
        and not {"build", ".gradle"}.intersection(path.relative_to(root).parts)
    ]


def review_list(root: Path = ROOT) -> list[tuple[str, int]]:
    """Return (relative path, line count) for files above REVIEW_LINES, largest first."""
    entries = []
    for path in source_files(root):
        count = len(path.read_text().splitlines())
        if count > REVIEW_LINES:
            entries.append((str(path.relative_to(root)), count))
    return sorted(entries, key=lambda entry: (-entry[1], entry[0]))


def main() -> int:
    entries = review_list()
    for name, count in entries:
        print(f"{count:6d} lines  {name}")
    print(f"Source review list: {len(entries)} files above {REVIEW_LINES} lines (design signal, not a failure)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Regression checks for tools/source_limits.py: design review list, never a failure."""
import importlib.util
import tempfile
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location(
    "source_limits", Path(__file__).resolve().with_name("source_limits.py")
)
source_limits = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(source_limits)


def write_source(root: Path, name: str, line_count: int) -> None:
    directory = root / "core"
    directory.mkdir(parents=True, exist_ok=True)
    (directory / name).write_text("\n".join(f"// line {index}" for index in range(line_count)) + "\n")


def run_case(files: dict[str, int]) -> list[tuple[str, int]]:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for name, line_count in files.items():
            write_source(root, name, line_count)
        return source_limits.review_list(root)


def main() -> None:
    assert run_case({"Small.kt": 150}) == [], "150 lines must not be listed"

    entries = run_case({"Mid.kt": 200, "Huge.kt": 1200, "Edge.kt": 151})
    assert [count for _, count in entries] == [1200, 200, 151], "review list must be sorted descending"
    assert entries[0][0] == "core/Huge.kt", "entries must carry relative paths"

    entries = run_case({"Generated.kt": 5000})
    assert len(entries) == 1 and entries[0][1] == 5000, "very long files are listed, never rejected"

    print("Source review checks passed: 150 silent, longer files listed descending, no failure path")


if __name__ == "__main__":
    main()

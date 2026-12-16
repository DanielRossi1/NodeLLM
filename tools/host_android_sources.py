"""Lists the Android-package sources that the host JVM build can compile, by directory discovery.

A file in android/app/src/main/java/nodellm/android is host-compilable when it imports no Android or
non-JVM platform package and every same-package file it names is host-compilable too (fixpoint). Files
that touch the Android SDK stay out of the host build without any per-file list.

Usage: python3 -I -B tools/host_android_sources.py   (prints one repository-relative path per line)
"""

from __future__ import annotations

import importlib.util
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACKAGE_DIR = Path("android/app/src/main/java/nodellm/android")
PLATFORM_REFERENCE = re.compile(r"(?<![\w.])(android|androidx|dalvik|com\.google\.android|org\.json|org\.bouncycastle)\.\w")
DECLARATION = re.compile(
    r"^(?:internal |public )?(?:data |sealed |abstract |open |enum |const )*"
    r"(?:fun|class|object|val|var|interface|typealias)\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?([A-Za-z_]\w*)",
    re.M,
)


def _load_boundary_module():
    """Reuses the comment and literal stripper of tools/boundary_checks.py (scripts run with -I)."""
    spec = importlib.util.spec_from_file_location("boundary_checks", ROOT / "tools" / "boundary_checks.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


def _body(text: str) -> str:
    """Source without package and import lines, so keywords in imports are not read as names."""
    return "\n".join(line for line in text.split("\n") if not line.startswith(("import ", "package ")))


def host_android_sources(package_dir: Path) -> list[str]:
    blank_non_code = _load_boundary_module().blank_non_code
    code = {path.stem: blank_non_code(path.read_text(encoding="utf-8")) for path in sorted(package_dir.glob("*.kt"))}
    platform = {stem for stem, text in code.items() if PLATFORM_REFERENCE.search(text)}
    owner: dict[str, set[str]] = {}
    for stem, text in code.items():
        text = _body(text)
        for match in DECLARATION.finditer(text):
            owner.setdefault(match.group(1), set()).add(stem)
    pure = set(code) - platform
    code = {stem: _body(text) for stem, text in code.items()}
    changed = True
    while changed:
        changed = False
        for stem in sorted(pure):
            for name, declarers in owner.items():
                if stem in declarers or name not in code[stem] or not re.search(rf"\b{re.escape(name)}\b", code[stem]):
                    continue
                if not declarers & pure:
                    pure.discard(stem)
                    changed = True
                    break
    return [f"{PACKAGE_DIR.as_posix()}/{stem}.kt" for stem in sorted(pure)]


if __name__ == "__main__":
    for relative in host_android_sources(ROOT / PACKAGE_DIR):
        print(relative)

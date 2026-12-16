"""Regression checks for tools/boundary_checks.py. Runs only on temporary trees, never the repository."""

import importlib.util
import json
import sys
import tempfile
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location(
    "boundary_checks", Path(__file__).resolve().with_name("boundary_checks.py")
)
boundary = importlib.util.module_from_spec(_SPEC)
sys.modules[_SPEC.name] = boundary
_SPEC.loader.exec_module(boundary)

CORE_FILE = "core/src/main/kotlin/nodellm/core/Sample.kt"
GATEWAY_FILE = "gateway/src/main/kotlin/nodellm/gateway/Sample.kt"


def write_tree(root: Path, files: dict[str, str]) -> None:
    for relative, text in files.items():
        target = root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")


def check_case(files: dict[str, str], update_first: bool = False) -> list[str]:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        write_tree(root, files)
        if update_first:
            errors, _ = boundary.update_allowlist(root)
            assert not errors, f"update must succeed on a clean tree: {errors}"
        return boundary.evaluate(root)


def base_files(core_text: str = "package x\n", gateway_text: str = "package y\n") -> dict[str, str]:
    return {CORE_FILE: core_text, GATEWAY_FILE: gateway_text}


def main() -> None:
    problems = check_case(base_files("import android.os.Bundle\n"))
    assert any(f"{CORE_FILE}:1:" in problem and "android.os.Bundle" in problem for problem in problems), problems

    problems = check_case(base_files(gateway_text="import nodellm.android.AndroidServer\n"))
    assert any(f"{GATEWAY_FILE}:1:" in problem for problem in problems), problems

    problems = check_case(base_files(gateway_text="import nodellm.host.Host\n"))
    assert any("nodellm.host" in problem for problem in problems), problems

    problems = check_case(base_files("import nodellm.gateway.Routes\n"))
    assert any("nodellm.gateway" in problem for problem in problems), problems

    gateway_import_of_core = check_case(base_files(gateway_text="import nodellm.core.Model\n"))
    assert gateway_import_of_core == [], "gateway may import core"

    problems = check_case(base_files(gateway_text="import java.io.File\n"), update_first=False)
    assert any("platform/I-O import java.io.File" in problem for problem in problems), problems

    unlisted_tree = base_files()
    assert check_case(unlisted_tree, update_first=True) == [], "an unchanged tree must pass after update"

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        write_tree(root, base_files(gateway_text="import java.io.File\n"))
        errors, note = boundary.update_allowlist(root)
        assert errors == [] and "in 1 files" in note, note
        assert boundary.evaluate(root) == [], "freshly updated tree must pass"
        write_tree(root, {CORE_FILE: "import java.net.URL\n"})
        problems = boundary.evaluate(root)
        assert any(f"{CORE_FILE}:1:" in problem and "java.net.URL" in problem for problem in problems), problems
        stored = json.loads((root / boundary.ALLOWLIST_RELATIVE).read_text(encoding="utf-8"))
        assert GATEWAY_FILE in stored["files"], "allowlist keeps the existing gateway entry"

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        write_tree(root, base_files(gateway_text="import java.io.File\n"))
        assert boundary.update_allowlist(root)[0] == []
        write_tree(root, {GATEWAY_FILE: "package y\n"})
        problems = boundary.evaluate(root)
        assert any("stale entry" in problem and GATEWAY_FILE in problem for problem in problems), problems

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        write_tree(root, base_files(gateway_text="import java.io.File\n"))
        assert boundary.update_allowlist(root)[0] == []
        before = (root / boundary.ALLOWLIST_RELATIVE).read_text(encoding="utf-8")
        write_tree(root, {CORE_FILE: "import java.net.URL\n"})
        errors, _ = boundary.update_allowlist(root)
        assert errors and "refusing to add" in errors[0], errors
        assert (root / boundary.ALLOWLIST_RELATIVE).read_text(encoding="utf-8") == before, "refused update must not write"

    comment_only = base_files(
        core_text=(
            "// import android.os.Bundle\n"
            "/* import java.io.File\n"
            "   /* nested import java.net.URL */\n"
            "   import nodellm.gateway.Routes */\n"
            "/** KDoc example\n * import java.nio.file.Path\n */\n"
            'val sample = "import android.os.Bundle"\n'
        ),
        gateway_text='val raw = """\nimport java.io.File\n"""\n',
    )
    assert check_case(comment_only) == [], "imports inside comments and literals must be ignored"

    print("Boundary checks passed: forbidden imports, ratchet add/stale, gateway-to-core allowed, comments ignored")


if __name__ == "__main__":
    main()

"""Regression checks for the committable-file walker: only .gitignore rules decide what is published.

The local .git/info/exclude and vault/git-info-exclude.txt do not travel with a clone, so they must not hide files here.
"""
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from gitignore_walk import list_committable  # noqa: E402


def write(root: Path, rel: str, text: str = "x\n") -> None:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def check_local_excludes_are_ignored(root: Path) -> None:
    write(root, ".git/info/exclude", "/local-only.txt\n/chat/\n")
    write(root, "vault/git-info-exclude.txt", "/vault-only.txt\n")
    write(root, "local-only.txt")
    write(root, "vault-only.txt")
    write(root, "chat/exchange.md")
    listed = list_committable(root)
    assert "local-only.txt" in listed, "a rule in .git/info/exclude hid a publishable file"
    assert "vault-only.txt" in listed, "a rule in vault/git-info-exclude.txt hid a publishable file"
    assert "chat/exchange.md" in listed, "chat/ is not ignored without a .gitignore rule"


def check_gitignore_rules_apply(root: Path) -> None:
    write(root, ".gitignore", "/chat/\n*.pem\nbuild/\n!keep.pem\n")
    write(root, "chat/exchange.md")
    write(root, "secret.pem")
    write(root, "keep.pem")
    write(root, "build/out.bin")
    write(root, "src/app.kt")
    listed = list_committable(root)
    assert "chat/exchange.md" not in listed, "the anchored /chat/ rule is not applied"
    assert "secret.pem" not in listed, "a *.pem rule is not applied"
    assert "keep.pem" in listed, "a negation rule is not applied"
    assert "build/out.bin" not in listed, "a directory rule is not applied"
    assert "src/app.kt" in listed, "a publishable file is missing"


def main() -> int:
    with tempfile.TemporaryDirectory() as directory:
        check_local_excludes_are_ignored(Path(directory))
    with tempfile.TemporaryDirectory() as directory:
        check_gitignore_rules_apply(Path(directory))
    print("gitignore walker checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())

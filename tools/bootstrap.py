"""Install the pinned local toolchain into .tools. Versions come only from tools/ci/pins.env.

Usage: python3 tools/bootstrap.py [--dry-run]
Order: tools/ci/bootstrap.sh (llama.cpp, QuickJS, MicroPython), Temurin JDK 21, Android SDK pieces, Gradle.
Existing pieces in .tools are kept (fast path). --dry-run prints the plan and writes nothing.
"""
import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # keeps -I runs working
from bootstrap_android import install_android, install_gradle
from bootstrap_pins import load_pins
from downloads import download, extract

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / ".tools"
PINS = load_pins(ROOT / "tools" / "ci" / "pins.env")


def install_jdk(dry: bool, manifest: dict) -> None:
    if (TOOLS / "jdk" / "bin" / "javac").exists():
        print("JDK present: skipped", flush=True)
        return
    if dry:
        print(f"[dry-run] would install {PINS['JDK_TAG']} into {TOOLS / 'jdk'}", flush=True)
        return
    archive = TOOLS / "downloads" / PINS["JDK_ARCHIVE"]
    download(PINS["JDK_URL"], archive, PINS["JDK_SHA256"])
    stage = TOOLS / "jdk-stage"
    shutil.rmtree(stage, ignore_errors=True)
    extract(archive, stage)
    next(stage.iterdir()).rename(TOOLS / "jdk")
    shutil.rmtree(stage, ignore_errors=True)
    manifest["jdk"] = {"version": PINS["JDK_TAG"], "sha256": PINS["JDK_SHA256"]}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--dry-run", action="store_true", help="print the plan without downloads or writes")
    dry = parser.parse_args().dry_run
    if dry:
        print("dry run: no downloads, no writes", flush=True)
    else:
        TOOLS.mkdir(exist_ok=True)
        # Pinned sources first: this script writes .tools/manifest.json, which the next steps extend.
        subprocess.run(["bash", str(ROOT / "tools" / "ci" / "bootstrap.sh")], cwd=ROOT, check=True)
    manifest_path = TOOLS / "manifest.json"
    manifest = json.loads(manifest_path.read_text()) if not dry and manifest_path.exists() else {}
    install_jdk(dry, manifest)
    install_android(TOOLS, PINS, dry)
    install_gradle(TOOLS, PINS, dry)
    if not dry:
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n")
        print("Portable toolchain ready inside repository", flush=True)


if __name__ == "__main__":
    main()

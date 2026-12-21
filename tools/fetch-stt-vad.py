#!/usr/bin/env python3
"""Fetches the pinned Silero VAD model for whisper.cpp (stdlib only).

Values come from tools/ci/pins.env (SILERO_VAD_*). The download goes to a temporary file, is checked for size and
SHA-256, and only then renamed into place, so a partial or altered file is never used. An existing file that already
matches is kept.

Usage: fetch-stt-vad.py [--out DIR]   (default DIR: build/stt-models; the Android build passes build/android-assets/stt)

Next to the model it writes `silero-vad.properties` (file, size, sha256). The Android app reads that pin from its assets
and checks the copy it installs against it (gateway SpeechVadPin / SpeechVadInstall).
"""
import argparse
import hashlib
import os
import sys
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PIN_FILE = "silero-vad.properties"


def pins(path: Path) -> dict:
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip()
    return values


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 16), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_pin(target_dir: Path, name: str, size: int, sha: str) -> None:
    text = f"file={name}\nsize={size}\nsha256={sha}\n"
    fd, temp = tempfile.mkstemp(dir=target_dir, prefix=PIN_FILE + ".", suffix=".part")
    with os.fdopen(fd, "w", encoding="utf-8") as out:
        out.write(text)
    os.chmod(temp, 0o644)
    os.replace(temp, target_dir / PIN_FILE)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out", type=Path, default=ROOT / "build" / "stt-models", help="directory for the model and its pin")
    args = parser.parse_args()
    values = pins(ROOT / "tools" / "ci" / "pins.env")
    name = values["SILERO_VAD_FILE"]
    size = int(values["SILERO_VAD_SIZE"])
    expected = values["SILERO_VAD_SHA256"]
    url = f'{values["SILERO_VAD_REPO"]}/resolve/{values["SILERO_VAD_REVISION"]}/{name}'
    target_dir = args.out if args.out.is_absolute() else ROOT / args.out
    target = target_dir / name
    target_dir.mkdir(parents=True, exist_ok=True)
    if target.is_file() and target.stat().st_size == size and sha256_of(target) == expected:
        write_pin(target_dir, name, size, expected)
        print(f"ok: {target} already present and verified")
        return 0
    fd, temp = tempfile.mkstemp(dir=target_dir, prefix=name + ".", suffix=".part")
    try:
        with os.fdopen(fd, "wb") as out, urllib.request.urlopen(url, timeout=120) as response:
            for chunk in iter(lambda: response.read(1 << 16), b""):
                out.write(chunk)
        actual_size = os.path.getsize(temp)
        actual = sha256_of(Path(temp))
        if actual_size != size or actual != expected:
            print(f"error: {name} size {actual_size} sha256 {actual} does not match the pin", file=sys.stderr)
            return 1
        os.replace(temp, target)
    finally:
        if os.path.exists(temp):
            os.unlink(temp)
    write_pin(target_dir, name, size, expected)
    print(f"ok: {target} ({size} bytes, sha256 {expected})")
    return 0


if __name__ == "__main__":
    sys.exit(main())

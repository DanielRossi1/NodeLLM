"""Fetch the pinned official QuickJS release into this repository."""
from pathlib import Path
from downloads import download, extract

ROOT = Path(__file__).resolve().parents[1]
VERSION = "2026-06-04"
SHA256 = "b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a"
archive = ROOT / ".tools/archives" / f"quickjs-{VERSION}.tar.xz"
download(f"https://bellard.org/quickjs/quickjs-{VERSION}.tar.xz", archive, SHA256)
extract(archive, ROOT / ".tools")

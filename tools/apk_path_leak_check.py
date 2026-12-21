#!/usr/bin/env python3
"""Fails when a built APK stores the repository root or the build user's home directory in any entry.

Compiler and linker paths are remapped at build time (native/CMakeLists.txt, tools/build-native.sh), so a clean APK
carries repository-relative paths only. Output is per entry: names and counts, never the matched path text.

Pinned third-party prebuilt binaries carry their own build machine's paths, which we cannot remap. When those paths
start with the same home directory as ours (a shared CI runner home), they are not our leak: an
occurrence that starts with a prefix listed in THIRD_PARTY_PREBUILT_PREFIXES is not counted.

Usage: apk_path_leak_check.py APK [--root REPO_ROOT]     (exit 0 clean, 1 leak, 2 unreadable APK)
       apk_path_leak_check.py --self-test
"""
import argparse
import os
import sys
import tempfile
import zipfile
from pathlib import Path


def leak_needles(root: Path) -> list[bytes]:
    """Absolute paths that must not appear: the repository root and the home directory that contains it."""
    needles = {str(root.resolve()), os.path.expanduser("~")}
    return sorted(needle.encode("utf-8") for needle in needles if len(needle) > 1)


# Build paths of pinned prebuilt libraries (not ours, not remappable). Each entry names its source and pin.
THIRD_PARTY_PREBUILT_PREFIXES: tuple[bytes, ...] = (
    # Static ONNX Runtime for Android (ONNXRUNTIME_ANDROID_ARM64_STATIC_SHA256 in tools/ci/pins.env), linked into
    # libnodellm-speech.so: built upstream on a CI runner, its assert strings carry that runner's source paths.
    b"/" + b"/".join([b"home", b"runner", b"work", b"onnxruntime-build"]) + b"/",
)


def count_own(data: bytes, needle: bytes) -> int:
    """Occurrences of the needle that do not start a listed third-party prebuilt path."""
    count, start = 0, data.find(needle)
    while start != -1:
        if not any(data.startswith(prefix, start) for prefix in THIRD_PARTY_PREBUILT_PREFIXES):
            count += 1
        start = data.find(needle, start + 1)
    return count


def scan_apk(apk: Path, needles: list[bytes]) -> dict[str, dict[bytes, int]]:
    """Map of entry name to {needle: occurrences} for every entry that contains a needle outside a prebuilt path."""
    leaks: dict[str, dict[bytes, int]] = {}
    with zipfile.ZipFile(apk) as archive:
        for info in archive.infolist():
            if info.is_dir():
                continue
            data = archive.read(info.filename)
            counts = {needle: count_own(data, needle) for needle in needles}
            counts = {needle: count for needle, count in counts.items() if count}
            if counts:
                leaks[info.filename] = counts
    return leaks


def self_test() -> int:
    """A synthetic APK with a leaking entry must fail, and a remapped one must pass. Paths are built at runtime."""
    root = Path("/" + "/".join(["home", "example-user", "Checkout"]))
    needles = leak_needles(root)
    with tempfile.TemporaryDirectory() as directory:
        leaking = Path(directory) / "leaking.apk"
        with zipfile.ZipFile(leaking, "w") as archive:
            archive.writestr("lib/arm64-v8a/libsample.so", b"debug " + str(root).encode() + b"/native/x.cpp")
            archive.writestr("classes.dex", b"clean")
        found = scan_apk(leaking, needles)
        assert set(found) == {"lib/arm64-v8a/libsample.so"}, f"leak not detected: {sorted(found)}"
        clean = Path(directory) / "clean.apk"
        with zipfile.ZipFile(clean, "w") as archive:
            archive.writestr("lib/arm64-v8a/libsample.so", b"debug ./native/x.cpp")
            archive.writestr("classes.dex", b"clean")
        assert scan_apk(clean, needles) == {}, "a remapped entry was reported as a leak"
        runner = Path("/" + "/".join(["home", "runner", "work", "NodeLLM", "NodeLLM"]))
        runner_needles = leak_needles(runner) + [str(runner.parents[2]).encode()]
        prebuilt = Path(directory) / "prebuilt.apk"
        with zipfile.ZipFile(prebuilt, "w") as archive:
            archive.writestr("lib/arm64-v8a/libspeech.so", THIRD_PARTY_PREBUILT_PREFIXES[0] + b"onnxruntime/core/x.cc")
        assert scan_apk(prebuilt, runner_needles) == {}, "a pinned third-party prebuilt path was reported as our leak"
        mixed = Path(directory) / "mixed.apk"
        with zipfile.ZipFile(mixed, "w") as archive:
            archive.writestr("lib/arm64-v8a/libspeech.so", THIRD_PARTY_PREBUILT_PREFIXES[0] + b"a.cc " + str(runner).encode() + b"/native/y.cpp")
        found = scan_apk(mixed, runner_needles)
        assert set(found) == {"lib/arm64-v8a/libspeech.so"}, "our own path next to a prebuilt path was not detected"
    assert all(len(needle) > 1 for needle in leak_needles(Path("/"))), "the filesystem root must not be a needle"
    print("apk path leak self-test passed")
    return 0


def main() -> int:
    if sys.argv[1:] == ["--self-test"]:
        return self_test()
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("apk", type=Path)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    arguments = parser.parse_args()
    try:
        leaks = scan_apk(arguments.apk, leak_needles(arguments.root))
    except (OSError, zipfile.BadZipFile) as error:
        print(f"apk-path-leak: cannot read {arguments.apk.name}: {error}", file=sys.stderr)
        return 2
    for name, counts in sorted(leaks.items()):
        print(f"apk-path-leak: {name}: {sum(counts.values())} occurrences of absolute build paths")
    print(f"apk-path-leak: {arguments.apk.name}: {len(leaks)} entries with absolute build paths")
    return 1 if leaks else 0


if __name__ == "__main__":
    sys.exit(main())

"""Host check: the thread tuner's cache key pins the llama.cpp commit; it must equal .tools/manifest.json."""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
TUNING = ROOT / "android/app/src/main/java/nodellm/android/ThreadTuning.kt"
MANIFEST = ROOT / ".tools/manifest.json"


def main() -> int:
    source = TUNING.read_text(encoding="utf-8")
    matches = re.findall(r'const val LLAMA_PIN = "([0-9a-f]{40})"', source)
    if len(matches) != 1:
        print(f"LLAMA_PIN: expected one 40-hex constant in {TUNING.name}, found {len(matches)}", file=sys.stderr)
        return 1
    commit = json.loads(MANIFEST.read_text(encoding="utf-8"))["llama.cpp"]["commit"]
    if matches[0] != commit:
        print(f"LLAMA_PIN {matches[0]} differs from manifest llama.cpp commit {commit}", file=sys.stderr)
        return 1
    print(f"LLAMA_PIN checks passed: {commit}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

"""Privacy guard: warning and error logs must never carry prompt, output, secret or URL-with-token text.

Scans the app, gateway, core and native sources for warning/error log calls (Log.w/e/wtf, LOGW/LOGE,
ANDROID_LOG_WARN/ERROR, System.err) and fails when an argument names user or model content.
Run with: python3 -I tools/log_privacy_checks.py [--self-test]
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCAN = ["android/app/src/main", "gateway/src/main", "core/src/main", "host/src/main", "native"]
EXTENSIONS = {".kt", ".java", ".cpp", ".c", ".hpp", ".h"}
WARNING_OR_ERROR = re.compile(
    r"(?:android\.util\.)?\bLog\.(?:w|e|wtf)\s*\(|\bLOG[WE]\s*\(|\bSystem\.err\.print\w*\s*\(|\bANDROID_LOG_(?:WARN|ERROR)\b")
# Words that may appear anywhere in a logged message (text, identifiers) and name excerpts or credentials.
BANNED_TEXT = re.compile(r"excerpt|transcript|secret|password|bearer|authorization|api[_-]?key", re.IGNORECASE)
# Content identifiers: matched in code (bare arguments and interpolations), not in fixed message text, so that a
# message such as "Prompt used the marker fallback" stays allowed while `${prompt}` or `prompt` as a value is flagged.
BANNED_IDENTIFIER = re.compile(r"\b(prompt|output|reply|response|answer)s?\b", re.IGNORECASE)
STRING_LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
INTERPOLATION = re.compile(r"\$\{([^}]*)\}|\$(\w+)")
# Excerpt plumbing must not come back: nothing may route text into a sink that reaches logcat.
BANNED_SINKS = re.compile(r"excerptSink|excerptLine")


def call_arguments(text: str, open_index: int) -> str:
    """Text between the parenthesis at [open_index] and its matching close, across lines."""
    depth = 0
    for index in range(open_index, len(text)):
        if text[index] == "(":
            depth += 1
        elif text[index] == ")":
            depth -= 1
            if depth == 0:
                return text[open_index + 1:index]
    return text[open_index + 1:]


def names_content(arguments: str) -> bool:
    """True when a warning/error call's arguments name excerpts or credentials, or pass prompt/output/reply values."""
    if BANNED_TEXT.search(arguments):
        return True
    literals = " ".join(STRING_LITERAL.findall(arguments))
    bare = STRING_LITERAL.sub('""', arguments)
    interpolated = " ".join(m.group(1) or m.group(2) or "" for m in INTERPOLATION.finditer(literals))
    return bool(BANNED_IDENTIFIER.search(bare + " " + interpolated))


def violations(name: str, text: str) -> list[str]:
    found = []
    for match in WARNING_OR_ERROR.finditer(text):
        # Calls that end with "(" in the match; a native level constant sits inside the call, so its parenthesis precedes it.
        open_index = match.end() - 1 if match.group(0).endswith("(") else text.rfind("(", 0, match.start())
        arguments = call_arguments(text, open_index)
        if names_content(arguments):
            line = text.count("\n", 0, match.start()) + 1
            found.append(f"{name}:{line}: warning/error log names content: {arguments.strip()[:120]}")
    for match in BANNED_SINKS.finditer(text):
        line = text.count("\n", 0, match.start()) + 1
        found.append(f"{name}:{line}: content excerpt sink is not allowed in logcat paths")
    return found


def scan() -> list[str]:
    failures = []
    for directory in SCAN:
        for path in sorted((ROOT / directory).rglob("*")):
            if path.suffix not in EXTENSIONS or {"build", ".gradle", "third_party"}.intersection(path.parts):
                continue
            if "test" in path.name.lower():
                continue
            failures += violations(str(path.relative_to(ROOT)), path.read_text(encoding="utf-8", errors="replace"))
    return failures


def self_test() -> None:
    leaking = 'Log.w("NodeLLM", "Raw output excerpt: text=\\"$text\\"")\n'
    assert violations("leak.kt", leaking), "excerpt at warning level must be flagged"
    multi = 'android.util.Log.e(\n  "NodeLLM",\n  "reply: ${reply.take(20)}")\n'
    assert violations("multi.kt", multi), "multi-line error call with reply text must be flagged"
    native = '__android_log_print(ANDROID_LOG_WARN, "x", "prompt=%s", prompt);\n'
    assert violations("leak.cpp", native), "native warning with prompt must be flagged"
    sink = 'GenerationStepLog.excerptSink = { android.util.Log.w("NodeLLM", it) }\n'
    assert violations("sink.kt", sink), "excerpt sink must be flagged"
    safe = 'Log.i("NodeLLM", "Generation done turn=$turn finish=${reason.name} rawSha=$digest")\n'
    assert not violations("safe.kt", safe), "info summary with digest is allowed"
    secret = 'Log.w("NodeLLM", "Connection failed: ${error.javaClass.name}")\n'
    assert not violations("ok.kt", secret), "class names only are allowed"


if __name__ == "__main__":
    self_test()
    if "--self-test" in sys.argv:
        print("Log privacy self-test passed")
        raise SystemExit(0)
    failures = scan()
    if failures:
        raise SystemExit("Log privacy check failed:\n" + "\n".join(failures))
    print("Log privacy checks passed: no warning or error log names prompt, output, reply, secret or excerpt content")

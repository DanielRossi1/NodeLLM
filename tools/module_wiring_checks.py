"""Wiring of the project-module hooks into the Android sandbox libraries (python3 -I tools/module_wiring_checks.py, run by
tools/check-native.sh). A runtime that receives a project frame but is not compiled with its module source fails only on the
phone ("module not found"), so each library's CMake target is checked here. When a built library is present, its symbols too."""
import re, subprocess, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I drops the script dir from sys.path
from host_toolchain import ndk_tool  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / 'native'
# (CMake file, target declaration, module source that must be in the target, JNI class that loads the library)
TARGETS = [
    ('python.cmake', 'add_library(nodellm_python SHARED', 'python-modules.c', 'SandboxPythonNative'),
    ('cmake/lua.cmake', 'add_library(nodellm_lua STATIC', 'lua-modules.c', 'SandboxLuaNative'),
    ('sandbox.cmake', 'add_library(nodellm_sandbox SHARED', 'js-modules.cpp', 'SandboxNative'),
]
HOOK_DEFINE = re.compile(r'^#define\s+mp_builtin___import__\s+nodellm_python_import\s*$', re.M)
HOOK_FUNCTION = re.compile(r'^mp_obj_t\s+nodellm_python_import\s*\(', re.M)
SYMBOLS = {'libnodellm_python.so': 'nodellm_python_import'}


def target_block(text: str, declaration: str) -> str | None:
    """The text of one add_library(...) call, from its declaration to the closing parenthesis."""
    start = text.find(declaration)
    if start < 0:
        return None
    end = text.find(')', start)
    return text[start:end] if end > 0 else None


def static_failures() -> list[str]:
    failures = []
    for cmake, declaration, source, jni_class in TARGETS:
        text = (NATIVE / cmake).read_text(encoding='utf-8')
        block = target_block(text, declaration)
        if block is None:
            failures.append(f'{cmake}: no "{declaration}" target')
        elif not re.search(rf'[\s/"]{re.escape(source)}(?=[\s)"]|$)', block, re.M):
            failures.append(f'{cmake}: target does not compile {source} (needed by {jni_class})')
    hook_port = (NATIVE / 'python-config/mpconfigport.h').read_text(encoding='utf-8')
    if not HOOK_DEFINE.search(hook_port):
        failures.append('python-config/mpconfigport.h: mp_builtin___import__ is not mapped to nodellm_python_import')
    if not HOOK_FUNCTION.search((NATIVE / 'python-modules.c').read_text(encoding='utf-8')):
        failures.append('python-modules.c: nodellm_python_import is not defined')
    return failures


def built_symbol_failures() -> list[str]:
    """Checks the exported hook of the python library when it is already built; skipped when the NDK or the build output is absent."""
    nm = ndk_tool('llvm-nm', required=False)  # skipped when no NDK is found; an explicit NODELLM_NDK_HOME is checked
    failures = []
    for library, symbol in SYMBOLS.items():
        path = ROOT / 'build/native' / library
        if nm is None or not path.exists():
            continue
        listed = subprocess.run([str(nm), '-D', '--defined-only', str(path)], capture_output=True, text=True, check=False).stdout
        if not re.search(rf'\sT {symbol}$', listed, re.M):
            failures.append(f'{library}: {symbol} is not exported')
    return failures


def main() -> int:
    failures = static_failures() + built_symbol_failures()
    for failure in failures:
        print(f'MODULE WIRING FAIL: {failure}', file=sys.stderr)
    if not failures:
        print('Module wiring checks passed: python, lua and quickjs targets compile their module sources; python import hook present')
    return 1 if failures else 0


if __name__ == '__main__':
    sys.exit(main())

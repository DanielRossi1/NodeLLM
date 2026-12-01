"""JNI naming rules and parsing of Kotlin sources and javap output (shared by tools/jni_checks.py and tools/jni_symbol_check.py)."""
import re
from dataclasses import dataclass

STRING_OR_COMMENT_RE = re.compile(r'"(?:\\.|[^"\\])*"|//.*$')
TOKEN_RE = re.compile(r'(?P<open>\{)|(?P<close>\})|\bexternal\s+fun\s+(?P<ext>\w+)'
                      r'|\b(?P<companion>companion\s+)?(?:class|object|interface)\b\s*(?P<decl>\w+)?')
PACKAGE_RE = re.compile(r'^\s*package\s+([\w.]+)', re.MULTILINE)
JAVAP_CLASS_RE = re.compile(r'\b(?:class|interface)\s+([\w.$]+)')
JAVAP_NATIVE_RE = re.compile(r'\bnative\s+[^(]*?([\w$]+)\(')


@dataclass(frozen=True)
class Declared:
    file: str
    line: int
    binary: str  # dotted binary name, nested classes joined with '$' (as javap prints them)
    method: str  # Kotlin name as written in the source


def code_of(line):
    """Source line without string literals and line comments, so braces and keywords inside them are ignored."""
    return STRING_OR_COMMENT_RE.sub('', line)


def parse_kotlin_externals(text, file='<text>'):
    package = PACKAGE_RE.search(text)
    prefix = f'{package.group(1)}.' if package else ''
    found, stack, depth, pending = [], [], 0, None  # stack: (class name, brace depth of its body)
    for lineno, raw in enumerate(text.splitlines(), 1):
        code = code_of(raw)
        for tok in TOKEN_RE.finditer(code):  # tokens are handled in order, so one-line bodies attribute correctly
            if tok.group('open'):
                depth += 1
                if pending:
                    stack.append((pending, depth))
                    pending = None
            elif tok.group('close'):
                if stack and stack[-1][1] == depth:
                    stack.pop()
                depth -= 1
            elif tok.group('ext'):
                if not stack:
                    raise ValueError(f'{file}:{lineno}: top-level external fun is not supported')
                found.append(Declared(file, lineno, prefix + '$'.join(name for name, _ in stack), tok.group('ext')))
            elif tok.group('decl') or tok.group('companion'):
                pending = tok.group('decl') or 'Companion'
        if pending and code.rstrip().endswith(')'):  # `class X(val a: Int)` without a body
            pending = None
    return found


def escape(text):
    """JNI name mangling: '.' and '/' become '_', '_' -> '_1', ';' -> '_2', '[' -> '_3', other characters -> '_0xxxx' (UTF-16 units)."""
    out = []
    for ch in text.replace('.', '/'):
        if ch == '/':
            out.append('_')
        elif ch == '_':
            out.append('_1')
        elif ch == ';':
            out.append('_2')
        elif ch == '[':
            out.append('_3')
        elif ch.isascii() and ch.isalnum():
            out.append(ch)
        else:
            raw = ch.encode('utf-16-be')
            out.extend('_0%04x' % int.from_bytes(raw[i:i + 2], 'big') for i in range(0, len(raw), 2))
    return ''.join(out)


def symbol(binary, method):
    return 'Java_' + escape(binary) + '_' + escape(method)


def parse_javap_natives(text):
    """(binary class, JVM method name) for every native method in `javap -p` output."""
    found, current = [], None
    for line in text.splitlines():
        if line and not line[0].isspace() and line.rstrip().endswith('{'):
            header = JAVAP_CLASS_RE.search(line)
            current = header.group(1) if header else None
        elif current and (native := JAVAP_NATIVE_RE.search(line)):
            found.append((current, native.group(1)))
    return found


def _matches(exported, base):
    return exported == base or exported.startswith(base + '__')  # '__' + signature marks overloads


def reconcile(natives, declared, exported):
    """Return (natives without an exported symbol, declared externals that are not JVM natives, exported symbols nobody declares)."""
    expected = [symbol(b, m) for b, m in natives]
    missing = [f'{b}.{m} -> {symbol(b, m)}' for (b, m), sym in zip(natives, expected)
               if not any(_matches(e, sym) for e in exported)]
    native_set = set(natives)
    unlinked = [f'{d.file}:{d.line} {d.binary}.{d.method}' for d in declared if (d.binary, d.method) not in native_set]
    orphans = sorted(e for e in exported if not any(_matches(e, sym) for sym in expected))
    return missing, unlinked, orphans

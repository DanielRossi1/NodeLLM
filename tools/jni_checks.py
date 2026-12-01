"""Static JNI guard (python3 -I tools/jni_checks.py, run by tools/check.sh): no `internal` external declarations,
plus self-tests for the naming rules. The post-build symbol check is tools/jni_symbol_check.py."""
import json, re, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I drops the script dir from sys.path
from jni_names import Declared, code_of, escape, parse_javap_natives, parse_kotlin_externals, reconcile, symbol  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / 'android/app/src/main/java'
# Kotlin mangles the JVM name of an `internal` member (nativeLoad -> nativeLoad$<module>): the JNI symbol then never matches.
INTERNAL_EXTERNAL_RE = re.compile(r'\binternal\b.*\bexternal\s+fun\b|\binternal\s+external\b')
FIXTURE_KT = '''package x.y
object Outer {
    external fun a(): Int
    class Inner {
        private external fun b(s: String): Int
    }
    val t = "}{"
    companion object { external fun c() }
}
'''
FIXTURE_JAVAP = '''Compiled from "NativeBackend.kt"
public final class x.y.NativeBackend : x.y.Base {
  public final native long nativeLoad(byte[], int);
  public final native java.lang.String[] nativeLogLines();
  public final int plain();
  static {};
}
'''


def static_violations():
    found = []
    for path in sorted(SOURCES.rglob('*.kt')):
        for lineno, raw in enumerate(path.read_text(encoding='utf-8').splitlines(), 1):
            if INTERNAL_EXTERNAL_RE.search(code_of(raw)):
                found.append(f'{path.relative_to(ROOT)}:{lineno}: {raw.strip()}')
    return found


def declared_in_sources():
    found = []
    for path in sorted(SOURCES.rglob('*.kt')):
        found += parse_kotlin_externals(path.read_text(encoding='utf-8'), str(path.relative_to(ROOT)))
    return found


def self_tests():
    decls = [(d.binary, d.method) for d in parse_kotlin_externals(FIXTURE_KT, 'fixture.kt')]
    natives = parse_javap_natives(FIXTURE_JAVAP)
    name = 'Java_x_y_NativeBackend_nativeLoad'
    return [
        ('escape underscore', escape('my_name') == 'my_1name'),
        ('escape nested class dollar', escape('nodellm.android.Outer$Inner') == 'nodellm_android_Outer_00024Inner'),
        ('escape non-ASCII and JNI separators', escape('é;[') == '_000e9_2_3'),
        ('escape supplementary plane (surrogates)', escape('\U0001F600') == '_0d83d_0de00'),
        ('symbol for plain method', symbol('nodellm.android.NativeBackend', 'nativeLoad')
         == 'Java_nodellm_android_NativeBackend_nativeLoad'),
        ('symbol for mangled name', symbol('nodellm.android.NativeBackend', 'nativeLoad$app_debug')
         == 'Java_nodellm_android_NativeBackend_nativeLoad_00024app_1debug'),
        ('kotlin attribution incl. nested, companion, braces in strings',
         decls == [('x.y.Outer', 'a'), ('x.y.Outer$Inner', 'b'), ('x.y.Outer$Companion', 'c')]),
        ('internal external flagged', bool(INTERNAL_EXTERNAL_RE.search(code_of('    internal external fun x()')))),
        ('internal modifier on external flagged', bool(INTERNAL_EXTERNAL_RE.search(code_of('internal override external fun x()')))),
        ('private external allowed', not INTERNAL_EXTERNAL_RE.search(code_of('    private external fun x()'))),
        ('plain external allowed', not INTERNAL_EXTERNAL_RE.search(code_of('external fun x()'))),
        ('internal non-external allowed', not INTERNAL_EXTERNAL_RE.search(code_of('internal fun x()'))),
        ('text in string ignored', not INTERNAL_EXTERNAL_RE.search(code_of('val s = "internal external fun"'))),
        ('javap natives parsed', natives == [('x.y.NativeBackend', 'nativeLoad'), ('x.y.NativeBackend', 'nativeLogLines')]),
        ('mangled native is missing', reconcile([('x.y.NativeBackend', 'nativeLoad$app_debug')], [], {name})[0] != []),
        ('overload signature suffix accepted', reconcile([('x.y.NativeBackend', 'nativeLoad')], [], {name + '__JI'})[0] == []),
        ('unexported native is missing', reconcile([('x.y.NativeBackend', 'nativeLoad')], [], set())[0] != []),
        ('declared but not native reported', reconcile([], [Declared('f.kt', 3, 'x.y.N', 'nativeLoad')], set())[1] != []),
        ('export without declaration reported', reconcile([], [], {'Java_x_y_Gone_run'})[2] == ['Java_x_y_Gone_run']),
    ]


def main():
    violations = static_violations()
    tests = self_tests()
    real_count = len(declared_in_sources())
    ok = not violations and all(passed for _, passed in tests) and real_count > 0
    print(json.dumps({'jni_checks': ok, 'internal_external_violations': violations, 'declared_externals': real_count,
                      'self_test': [{'check': n, 'pass': p} for n, p in tests]}, indent=2))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())

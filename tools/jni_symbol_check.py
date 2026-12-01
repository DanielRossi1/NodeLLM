"""Post-build JNI check (python3 -I tools/jni_symbol_check.py, run by tools/build-android.sh after gradle).
Every native method javap finds in the compiled Kotlin classes must be exported by a built libnodellm*.so.
  python3 -I tools/jni_symbol_check.py [--classes DIR] [--libs DIR]"""
import argparse, json, subprocess, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I drops the script dir from sys.path
from jni_names import parse_javap_natives, parse_kotlin_externals, reconcile  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / 'android/app/src/main/java'
JAVAP = ROOT / '.tools/jdk/bin/javap'


def die(message):
    sys.stderr.write(f'jni-symbol-check: {message}\n')
    raise SystemExit(1)


def run(command):
    res = subprocess.run(command, capture_output=True, text=True)
    if res.returncode:
        die(f'{Path(command[0]).name} failed with exit {res.returncode}: {res.stderr.strip()[:400]}')
    return res.stdout


def ndk_nm():
    version = json.loads((ROOT / '.tools/manifest.json').read_text())['ndk']['version']
    return ROOT / '.tools/android-sdk/ndk' / version / 'toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm'


def declared():
    found = []
    for path in sorted(SOURCES.rglob('*.kt')):
        found += parse_kotlin_externals(path.read_text(encoding='utf-8'), str(path.relative_to(ROOT)))
    return found


def exported(libs, nm):
    symbols, names = set(), []
    for lib in sorted(libs.glob('libnodellm*.so')):
        names.append(lib.name)
        for line in run([str(nm), '-D', '--defined-only', str(lib)]).splitlines():
            fields = line.split()
            if fields and fields[-1].startswith('Java_'):
                symbols.add(fields[-1])
    return symbols, names


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--classes', type=Path, default=ROOT / 'android/app/build/tmp/kotlin-classes/debug')
    p.add_argument('--libs', type=Path, default=ROOT / 'build/native-libs/arm64-v8a')
    a = p.parse_args()
    decls = declared()
    if not decls:
        die(f'no external fun found under {SOURCES.relative_to(ROOT)}')
    if not a.classes.is_dir():
        die(f'compiled Kotlin classes not found: {a.classes} (run the gradle build first)')
    nm = ndk_nm()
    if not nm.is_file():
        die(f'llvm-nm not found: {nm}')
    symbols, libs = exported(a.libs, nm)
    if not libs:
        die(f'no libnodellm*.so in {a.libs} (run tools/build-native.sh first)')
    binaries = sorted({d.binary for d in decls})
    natives = parse_javap_natives(run([str(JAVAP), '-p', '-cp', str(a.classes), *binaries]))
    missing, unlinked, orphans = reconcile(natives, decls, symbols)
    report = {'libs': libs, 'declared_externals': len(decls), 'jvm_native_methods': len(natives),
              'exported_jni_symbols': len(symbols), 'missing_symbols': missing,
              'declared_but_not_native': unlinked, 'warning_exports_without_declaration': orphans,
              'pass': not missing and not unlinked}
    print(json.dumps(report, indent=2))
    return 0 if report['pass'] else 1


if __name__ == '__main__':
    sys.exit(main())

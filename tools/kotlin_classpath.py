"""Kotlin compiler for the host checks (python3 -I tools/kotlin_classpath.py; sourced via tools/compiler-env.sh).

Prints shell assignments: KOTLIN_VERSION, KOTLIN_COMPILER_CLASSPATH (every jar the embeddable compiler loads)
and KOTLIN_STDLIB_JAR. Only the Kotlin version declared in android/build.gradle.kts is accepted, so a
leftover 1.9.x jar is never selected. Jars are searched by file name in every cache root, whatever its layout
(Gradle's modules-2/files-2.1 hash directories or a flat folder). KOTLIN_COMPILER_JAR, when set, names the
compiler and its directory supplies the rest.
"""
import os
import re
import shlex
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BUILD_FILE = ROOT / 'android/build.gradle.kts'
# Kotlin artifacts loaded by the embeddable compiler; they must all be at the project's Kotlin version.
KOTLIN_ARTIFACTS = ['kotlin-compiler-embeddable', 'kotlin-stdlib', 'kotlin-script-runtime', 'kotlin-reflect',
                    'kotlin-daemon-embeddable', 'kotlin-build-common', 'kotlin-util-io', 'kotlin-scripting-common',
                    'kotlin-scripting-jvm', 'kotlin-scripting-compiler-embeddable', 'kotlin-scripting-compiler-impl-embeddable']
# Non-Kotlin libraries of the compiler at Kotlin 2.0.21 (the versions Gradle caches for that build).
COMPILER_LIBRARIES = ['trove4j-1.0.20200330', 'annotations-23.0.0', 'kotlinx-coroutines-core-jvm-1.6.4']


def die(message: str) -> None:
    sys.stderr.write(f'kotlin-classpath: {message}\n')
    raise SystemExit(1)


def kotlin_version() -> str:
    match = re.search(r'org\.jetbrains\.kotlin\.android"\)\s*version\s*"([^"]+)"', BUILD_FILE.read_text(encoding='utf-8'))
    if not match:
        die(f'the Kotlin Android plugin version is not declared in {BUILD_FILE.relative_to(ROOT)}')
    return match.group(1)


def cache_roots() -> list[Path]:
    configured = [os.environ.get('GRADLE_CACHE_ROOT'), os.environ.get('MAVEN_CACHE_ROOT'),
                  str(ROOT / '.gradle-home/caches/modules-2/files-2.1'), str(ROOT / '.tools/gradle/lib')]
    roots: list[Path] = []
    for value in configured:
        path = Path(value) if value else None
        if path and path.is_dir() and path not in roots:
            roots.append(path)
    return roots


def index_jars(roots: list[Path]) -> dict[str, Path]:
    """First jar of each file name, in root order and then path order (deterministic)."""
    index: dict[str, Path] = {}
    for root in roots:
        for jar in sorted(root.rglob('*.jar')):
            index.setdefault(jar.name, jar)
    return index


def from_compiler_override(override: Path) -> tuple[list[Path], Path]:
    if not override.is_file():
        die(f'KOTLIN_COMPILER_JAR does not exist: {override}')
    jars = sorted(override.parent.glob('*.jar'))
    stdlib = next((jar for jar in jars if jar.name.startswith('kotlin-stdlib-')), None)
    if stdlib is None:
        die(f'no kotlin-stdlib jar next to {override}')
    return jars, stdlib


def from_caches(version: str) -> tuple[list[Path], Path]:
    roots = cache_roots()
    index = index_jars(roots)
    stdlib_name = f'kotlin-stdlib-{version}.jar'
    required = [f'kotlin-compiler-embeddable-{version}.jar', stdlib_name] + [f'{library}.jar' for library in COMPILER_LIBRARIES]
    missing = [name for name in required if name not in index]
    if missing:
        searched = ', '.join(str(root) for root in roots) or 'no cache root exists'
        die(f'Kotlin {version} jars not found: {", ".join(missing)}. Searched: {searched}. '
            'Run the Gradle build once (it caches Kotlin) or set KOTLIN_COMPILER_JAR; no software was installed.')
    names = [f'{artifact}-{version}.jar' for artifact in KOTLIN_ARTIFACTS] + [f'{library}.jar' for library in COMPILER_LIBRARIES]
    jars = [index[name] for name in names if name in index]
    return jars, index[stdlib_name]


def main() -> int:
    version = kotlin_version()
    override = os.environ.get('KOTLIN_COMPILER_JAR')
    jars, stdlib = from_compiler_override(Path(override)) if override else from_caches(version)
    print(f'KOTLIN_VERSION={shlex.quote(version)}')
    print(f'KOTLIN_COMPILER_CLASSPATH={shlex.quote(":".join(str(jar) for jar in jars))}')
    print(f'KOTLIN_STDLIB_JAR={shlex.quote(str(stdlib))}')
    return 0


if __name__ == '__main__':
    sys.exit(main())

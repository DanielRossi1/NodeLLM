#!/usr/bin/env bash
# Source this from repository scripts; all generated files stay under build/.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/repo-jdk.sh"
export TMPDIR="$PWD/build/tmp"
mkdir -p "$TMPDIR"
# Kotlin compiler jars for the project's Kotlin version: see tools/kotlin_classpath.py for the search order.
kotlin_env=$(python3 -I "$(dirname "${BASH_SOURCE[0]}")/kotlin_classpath.py") || exit 1
eval "$kotlin_env"
kotlin_classpath="$KOTLIN_COMPILER_CLASSPATH"
stdlib="$KOTLIN_STDLIB_JAR"
find_first() { find "$1" -name "$2" -type f 2>/dev/null | sort | head -n 1; }
cache_root="$PWD/.gradle-home/caches/modules-2/files-2.1"
gson="${GSON_JAR:-}"
if [[ -z "$gson" ]]; then
  gson=$(find_first "${MAVEN_CACHE_ROOT:-$cache_root}" 'gson-2.10.1.jar')
fi
if [[ -z "$gson" || ! -f "$gson" ]]; then
  echo 'Cached Gson unavailable. Set GSON_JAR; no dependency was downloaded.' >&2
  exit 1
fi
# NODELLM_HOST_JAR lets a run build into its own directory, so concurrent runs never rewrite a shared jar.
host_jar="${NODELLM_HOST_JAR:-build/nodellm-host.jar}"
runtime_classpath="$host_jar:$stdlib:$gson"
# Recompiles only when a source, the compiler or Gson changed (a stamp records the inputs of the last build).
# The jar is replaced atomically and the build holds a lock, so no JVM reads a half-written jar.
compile_workspace() {
  local stamp="$host_jar.stamp" partial="${host_jar%.jar}.partial.$$.jar" key after
  # Source discovery: the core, gateway and host trees, plus the Android-package sources that import no platform API
  # (tools/host_android_sources.py). No per-file list. Discovery runs under the lock, and again after the compile: a file
  # added, removed or edited meanwhile (another agent or an editor) would give a jar that mixes versions or misses a class,
  # so such a jar is discarded and the build fails instead of being checked.
  _discover_sources() {
    find core/src gateway/src host/src -name '*.kt' | sort
    python3 -I -B "$(dirname "${BASH_SOURCE[0]}")/host_android_sources.py"
  }
  _key_of_sources() { # reads one source path per line on stdin
    local -a files
    mapfile -t files
    { printf '%s\0' "${files[@]}" | xargs -0 sha256sum; printf '%s\n' "$kotlin_classpath" "$stdlib" "$gson"; } | sha256sum | cut -d' ' -f1
  }
  mkdir -p "$(dirname "$host_jar")"
  (
    flock 9
    sources=()
    mapfile -t sources < <(_discover_sources)
    key=$(printf '%s\n' "${sources[@]}" | _key_of_sources)
    if [[ -f "$host_jar" && "$(cat "$stamp" 2>/dev/null)" == "$key" ]]; then echo "Host jar is up to date: $host_jar"; exit 0; fi
    rm -f "$partial"
    java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
      -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$stdlib:$gson" \
      -d "$partial" "${sources[@]}" || { rm -f "$partial"; exit 1; }
    after=$(_discover_sources | _key_of_sources)
    if [[ "$after" != "$key" ]]; then rm -f "$partial"; echo "Sources changed while the host jar was compiled; rerun the build." >&2; exit 1; fi
    mv -f "$partial" "$host_jar"
    echo "$key" > "$stamp.partial.$$" && mv -f "$stamp.partial.$$" "$stamp"
  ) 9>"$host_jar.lock"
}

#!/usr/bin/env bash
# Actual Android storage adapter on JVM; own host files and explicit AtomicFile stand-in.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-key-storage-host
mkdir -p "$output_dir"
mapfile -t storage_sources < <(find test-fixtures/android-key-storage-host -maxdepth 1 -name '*.kt' | sort)
storage_sources+=(android/app/src/main/java/nodellm/android/KeyStorage.kt)
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
 -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
 -d "$output_dir/checks.jar" "${storage_sources[@]}" > "$output_dir/compile.log" 2>&1
run_dir=$(mktemp -d "$PWD/$output_dir/run-XXXXXX")
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" nodellm.android.SizeChecksKt "$run_dir/state"

#!/usr/bin/env bash
# Host test for the WebView renderer crash policy (pure Kotlin, no Android runtime).
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-webview-host
mkdir -p "$output_dir"
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
  -d "$output_dir/checks.jar" android/app/src/main/java/nodellm/android/RendererCrashPolicy.kt \
  test-fixtures/android-webview-host/RendererCrashChecks.kt > "$output_dir/compile.stdout" 2> "$output_dir/compile.stderr"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" nodellm.android.RendererCrashChecksKt
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
  -d "$output_dir/epoch.jar" android/app/src/main/java/nodellm/android/BridgeEpoch.kt \
  test-fixtures/android-webview-host/BridgeEpochChecks.kt > "$output_dir/epoch-compile.stdout" 2> "$output_dir/epoch-compile.stderr"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/epoch.jar:$runtime_classpath" nodellm.android.BridgeEpochChecksKt
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
  -d "$output_dir/console.jar" android/app/src/main/java/nodellm/android/WebConsoleLog.kt \
  test-fixtures/android-webview-host/WebConsoleLogChecks.kt > "$output_dir/console-compile.stdout" 2> "$output_dir/console-compile.stderr"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/console.jar:$runtime_classpath" nodellm.android.WebConsoleLogChecksKt

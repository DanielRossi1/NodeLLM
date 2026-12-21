#!/usr/bin/env bash
# JVM fault injection for the Android shutdown source; no phone, model or process kill.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/shutdown-host
mkdir -p "$output_dir"
mapfile -t shutdown_sources < <(find test-fixtures/android-shutdown-host -name '*.kt' | sort)
shutdown_sources+=(android/app/src/main/java/nodellm/android/NodeShutdown.kt gateway/src/main/kotlin/nodellm/gateway/StopOnce.kt gateway/src/main/kotlin/nodellm/gateway/ShutdownOrder.kt)
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$stdlib" \
  -d "$output_dir/checks.jar" "${shutdown_sources[@]}" > "$output_dir/compile.log" 2>&1
for scenario in duplicate listener-fault create-fault start-fault; do
  java -cp "$output_dir/checks.jar:$stdlib" nodellm.android.ShutdownChecksKt "$scenario" | tee "$output_dir/$scenario.json"
done

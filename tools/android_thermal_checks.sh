#!/usr/bin/env bash
# Actual thermal-zone classifier on JVM; sysfs reading and HardwarePropertiesManager need a device and are not run here.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-thermal-host
mkdir -p "$output_dir"
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
  -d "$output_dir/checks.jar" test-fixtures/android-thermal-host/ThermalZoneChecks.kt \
  android/app/src/main/java/nodellm/android/ThermalZones.kt > "$output_dir/compile.stdout" 2> "$output_dir/compile.stderr"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" nodellm.android.ThermalZoneChecksKt

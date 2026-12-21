#!/usr/bin/env bash
# Actual Android transport source and NanoHTTPD on JVM with dependency stubs; no sockets/phone/model.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-response-host
mkdir -p "$output_dir"
nanohttpd=$(find_first "$cache_root" 'nanohttpd-2.3.1.jar')
if [[ -z "$nanohttpd" ]]; then
  echo 'Cached NanoHTTPD unavailable; no dependency was downloaded.' >&2
  exit 1
fi
mapfile -t response_sources < <(find test-fixtures/android-response-host -name '*.kt' | sort)
response_sources+=(android/app/src/main/java/nodellm/android/AndroidServer.kt gateway/src/main/kotlin/nodellm/gateway/ServerCaches.kt gateway/src/main/kotlin/nodellm/gateway/AllowedHosts.kt)
response_sources+=(android/app/src/main/java/nodellm/android/ConnectionPool.kt gateway/src/main/kotlin/nodellm/gateway/HttpReasons.kt gateway/src/main/kotlin/nodellm/gateway/Reply.kt core/src/main/kotlin/nodellm/core/SnapshotFields.kt gateway/src/main/kotlin/nodellm/gateway/RequestBodyLimits.kt gateway/src/main/kotlin/nodellm/gateway/AudioDecoder.kt gateway/src/main/kotlin/nodellm/gateway/AudioUpload.kt gateway/src/main/kotlin/nodellm/gateway/MultipartForm.kt android/app/src/main/java/nodellm/android/ConnectionLimits.kt android/app/src/main/java/nodellm/android/ConnectionAdmission.kt android/app/src/main/java/nodellm/android/ConnectionHandler.kt android/app/src/main/java/nodellm/android/RequestDeadline.kt android/app/src/main/java/nodellm/android/ConnectionFailure.kt)
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$stdlib:$gson:$nanohttpd" \
  -d "$output_dir/checks.jar" "${response_sources[@]}" > "$output_dir/compile.log" 2>&1
java -cp "$output_dir/checks.jar:$stdlib:$gson:$nanohttpd" TransportChecksKt

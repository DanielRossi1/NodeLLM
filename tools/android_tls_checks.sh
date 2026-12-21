#!/usr/bin/env bash
# Actual TLS identity/server and extracted snapshot getter; memory-only KeyStore, no sockets or Android.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-tls-host
mkdir -p "$output_dir"
bc_classpath=""
for artifact in bcprov bcpkix bcutil; do
  jar=$(find_first "$cache_root/org.bouncycastle/$artifact-jdk18on/1.86" '*.jar')
  if [[ -z "$jar" ]]; then echo "Cached $artifact 1.86 unavailable; no download attempted." >&2; exit 1; fi
  bc_classpath="$bc_classpath:$jar"
done
nanohttpd=$(find_first "$cache_root" 'nanohttpd-2.3.1.jar')
if [[ -z "$nanohttpd" ]]; then echo 'Cached NanoHTTPD unavailable; no download attempted.' >&2; exit 1; fi
python3 - "$output_dir/SnapshotUnderTest.kt" <<'PY'
from pathlib import Path
import re,sys
source=Path('android/app/src/main/java/nodellm/android/AndroidNodeControl.kt').read_text()
matches=re.findall(r'"fingerprint" to ([^\n]+),\n',source)
if len(matches)!=1:raise SystemExit('Snapshot fingerprint expression changed: review the host extraction')
Path(sys.argv[1]).write_text('import nodellm.android.*\nimport nodellm.core.SnapshotFields\nfun <T> field(name: String, block: () -> T): T? = SnapshotFields.read(mutableListOf(), name, null, block)\nfun snapshotFingerprint(node: NodeRuntime): String? = '+matches[0]+'\n')
PY
mapfile -t tls_sources < <(find test-fixtures/android-tls-host -maxdepth 1 -name '*.kt' | sort)
tls_sources+=(android/app/src/main/java/nodellm/android/TlsIdentity.kt android/app/src/main/java/nodellm/android/AndroidServer.kt gateway/src/main/kotlin/nodellm/gateway/ServerCaches.kt)
tls_sources+=(android/app/src/main/java/nodellm/android/ConnectionPool.kt gateway/src/main/kotlin/nodellm/gateway/HttpReasons.kt gateway/src/main/kotlin/nodellm/gateway/Reply.kt core/src/main/kotlin/nodellm/core/SnapshotFields.kt gateway/src/main/kotlin/nodellm/gateway/RequestBodyLimits.kt gateway/src/main/kotlin/nodellm/gateway/AudioDecoder.kt gateway/src/main/kotlin/nodellm/gateway/AudioUpload.kt gateway/src/main/kotlin/nodellm/gateway/MultipartForm.kt android/app/src/main/java/nodellm/android/ConnectionLimits.kt android/app/src/main/java/nodellm/android/ConnectionAdmission.kt android/app/src/main/java/nodellm/android/ConnectionHandler.kt android/app/src/main/java/nodellm/android/RequestDeadline.kt android/app/src/main/java/nodellm/android/ConnectionFailure.kt)
tls_sources+=(gateway/src/main/kotlin/nodellm/gateway/TlsParameters.kt gateway/src/main/kotlin/nodellm/gateway/TlsCertificateRenewal.kt gateway/src/main/kotlin/nodellm/gateway/TlsAddressRenewal.kt android/app/src/main/java/nodellm/android/ReloadableKeyManager.kt gateway/src/main/kotlin/nodellm/gateway/AllowedHosts.kt)
tls_sources+=(test-fixtures/android-response-host/GatewayStubs.kt test-fixtures/android-response-host/AndroidLogStub.kt "$output_dir/SnapshotUnderTest.kt")
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$stdlib:$gson:$nanohttpd$bc_classpath" \
  -d "$output_dir/checks.jar" "${tls_sources[@]}" > "$output_dir/compile.log" 2>&1
java -cp "$output_dir/checks.jar:$stdlib:$gson:$nanohttpd$bc_classpath" GuardReadChecksKt
java -cp "$output_dir/checks.jar:$stdlib:$gson:$nanohttpd$bc_classpath" SwapChecksKt
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$output_dir/checks.jar:$stdlib:$nanohttpd" \
  -d "$output_dir/legacy-caller.jar" test-fixtures/android-tls-host/legacy/*.kt > "$output_dir/legacy-compile.log" 2>&1
java -cp "$output_dir/checks.jar:$output_dir/legacy-caller.jar:$stdlib:$gson:$nanohttpd" LegacyCallerKt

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
runtime_classpath="build/nodellm-host.jar:$stdlib:$gson"
compile_workspace() {
  mapfile -t sources < <(find core/src gateway/src host/src -name '*.kt' | sort)
  sources+=(android/app/src/main/java/nodellm/android/HubModelHeader.kt android/app/src/main/java/nodellm/android/HubHttp.kt android/app/src/main/java/nodellm/android/HubCatalog.kt android/app/src/main/java/nodellm/android/ModelDownload.kt android/app/src/main/java/nodellm/android/DownloadMessages.kt android/app/src/main/java/nodellm/android/DownloadRetry.kt android/app/src/main/java/nodellm/android/DownloadTransfer.kt android/app/src/main/java/nodellm/android/DownloadNetworkPause.kt)
  sources+=(android/app/src/main/java/nodellm/android/CpuReadings.kt android/app/src/main/java/nodellm/android/SysfsFiles.kt android/app/src/main/java/nodellm/android/SysfsCpuFrequencySource.kt android/app/src/main/java/nodellm/android/NativeToolSchema.kt)
  sources+=(android/app/src/main/java/nodellm/android/NativePrompt.kt android/app/src/main/java/nodellm/android/GenerationStepLog.kt)
  sources+=(android/app/src/main/java/nodellm/android/NativeGenerationErrors.kt)
  sources+=(android/app/src/main/java/nodellm/android/DownloadAutoResume.kt)
  sources+=(android/app/src/main/java/nodellm/android/PrefixSignatureFiles.kt)
  sources+=(android/app/src/main/java/nodellm/android/PromptSpans.kt)
  sources+=(android/app/src/main/java/nodellm/android/ChannelWork.kt)
  sources+=(android/app/src/main/java/nodellm/android/ExternalLinks.kt)
  java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$stdlib:$gson" \
    -d build/nodellm-host.jar "${sources[@]}"
}

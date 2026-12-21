#!/usr/bin/env bash
# Actual storage/repository source on JVM; explicit platform stand-ins and own fixture files only.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/compiler-env.sh
output_dir=build/android-model-storage-host
mkdir -p "$output_dir"
mapfile -t storage_sources < <(find test-fixtures/android-model-storage-host -type f -name '*.kt' | sort)
storage_sources+=(android/app/src/main/java/nodellm/android/AndroidModelRepository.kt)
storage_sources+=(android/app/src/main/java/nodellm/android/ModelStorage.kt)
storage_sources+=(android/app/src/main/java/nodellm/android/ModelLoadPlan.kt android/app/src/main/java/nodellm/android/ProjectorPair.kt android/app/src/main/java/nodellm/android/ProjectorAdmin.kt) # projector-aware load plan
storage_sources+=(android/app/src/main/java/nodellm/android/ModelSelection.kt)
storage_sources+=(android/app/src/main/java/nodellm/android/SpeechModelMemory.kt) # STT library verdict and residency reserve (internal object)
storage_sources+=(android/app/src/main/java/nodellm/android/VoiceModels.kt android/app/src/main/java/nodellm/android/TtsPackageDownload.kt) # TTS packages in the library payload
storage_sources+=(android/app/src/main/java/nodellm/android/ImageModelMemory.kt) # library RAM verdict of image models
storage_sources+=(android/app/src/main/java/nodellm/android/FixedPromptCount.kt) # result type of the fixed-prompt stand-in
storage_sources+=(android/app/src/main/java/nodellm/android/ModelAutomaticLimits.kt) # Automatic limits through LoadPlanner
storage_sources+=(android/app/src/main/java/nodellm/android/MemAvailable.kt) # default MemAvailable reader of ModelStorage (fixtures inject their own)
storage_sources+=(android/app/src/main/java/nodellm/android/DownloadMessages.kt) # used by ModelStorage.import
storage_sources+=(android/app/src/main/java/nodellm/android/LoadRecoveryGate.kt) # used by ModelStorage.restore
storage_sources+=(android/app/src/main/java/nodellm/android/NetworkStatus.kt) # used by AndroidModelRepository downloads
storage_sources+=(android/app/src/main/java/nodellm/android/DownloadNetworkWatch.kt) # started by AndroidModelRepository
storage_sources+=(android/app/src/main/java/nodellm/android/NativeHandleLease.kt android/app/src/main/java/nodellm/android/DiffusionGpuProbe.kt) # image engine lifetime and GPU probe
# Same-module core properties retain the smart casts used by the Android product compilation.
for name in ModelDescriptor ModelRegistry ModelDescriptorRefresh ModelData GgufMetadata GgufHeaderInput KvShapeReader CpuTopology ThreadPlanning ModelSizeLimit RememberedModel BatchPlanning ModelPresets; do
  storage_sources+=("core/src/main/kotlin/nodellm/core/$name.kt")
done
java -Djava.io.tmpdir="$TMPDIR" -cp "$kotlin_classpath" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 1.8 -classpath "$runtime_classpath" \
  -d "$output_dir/checks.jar" "${storage_sources[@]}" > "$output_dir/compile.stdout" 2> "$output_dir/compile.stderr"
run_dir=$(mktemp -d "$PWD/$output_dir/run-XXXXXX")
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.ContextMatrixChecksKt "$run_dir/state"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.AutomaticLoadChecksKt "$run_dir/automatic"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.ContextChoiceChecksKt "$run_dir/context-choice"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.RememberedWakeChecksKt "$run_dir/wake"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.SelectionRollbackChecksKt "$run_dir/selection"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.ProjectorLoadChecksKt "$run_dir/projector"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.TextMemoryChecksKt "$run_dir/text-memory"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.ModelRemovalChecksKt "$run_dir/model-removal"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.ImageMemoryChecksKt "$run_dir/image-memory"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.SpeechTtsChecksKt "$run_dir/speech-tts"
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.DiffusionLifetimeChecksKt
java -Djava.io.tmpdir="$TMPDIR" -cp "$output_dir/checks.jar:$runtime_classpath" \
  nodellm.android.LibraryPlanningChecksKt "$run_dir/library-planning"

# Cleanup audit: Android app, androidTest, native C/C++/JNI, Gradle, resources (read-only)

Status: audit only. No source, test, Gradle, manifest, or resource file was edited. The only new file is this report. The host compile wrote `build/cleanup-audit-b/host.jar` (a build artifact under `build/`, as the audit brief allowed). Findings are candidates for a later agent. Each has evidence, a risk level (L/M/H), and the checks to rerun. Items marked `verify` need a check before any deletion.

## 1. Scope and method

Scope:

- `android/app/src/main/java/nodellm/android` (136 Kotlin files, 6,443 lines) and `android/app/src/main/AndroidManifest.xml`, `res/`.
- `android/app/src/androidTest` (73 Kotlin files).
- `android/app/build.gradle.kts`, `android/build.gradle.kts`, `android/settings.gradle.kts`, `gradle.properties`.
- `native/` (C/C++/JNI, 467 files including vendored trees, `native/CMakeLists.txt`, `native/*.cmake`, `native/third_party/`, `native/patches/`, `native/experimental/`).
- `test-fixtures/` (Kotlin host stand-ins and JSON fixtures) and the empty `include/` directory.

Evidence used:

1. Private compile (after the tree stopped changing): `NODELLM_HOST_JAR=build/cleanup-audit-b/host.jar bash -c 'source tools/compiler-env.sh && compile_workspace'`. Exit 0. Log: `/tmp/claude-1000/s/789039825778/scratchpad/compile3.log`. The compile covers core, gateway, host and the fixed list of Android files in `tools/compiler-env.sh`. It does not compile the rest of `android/app/src/main`, so it is not a full Android warnings run. Two earlier attempts failed with unresolved symbols from files being edited concurrently; those errors were transient.
2. Identifier frequency: every identifier in all Kotlin sources (core, gateway, host, tools, test-fixtures, android main and androidTest) was counted with `grep -ohw`. A member or top-level name with count 1 (its definition only) is unreferenced. Overrides and framework callbacks were checked by hand.
3. Per-declaration reference scan: for each top-level Android declaration, counts split by main, androidTest, and core/gateway/host/tools files.
4. JNI cross-check: every Kotlin `external fun` name compared with every `Java_nodellm_*` export under `native/` and `include/`, in both directions.
5. CMake and build-graph check: every source named in `native/CMakeLists.txt` and `native/*.cmake` checked for existence, plus a check of which native files any build script, CMake file, test runner, or doc mentions.
6. androidTest reachability: a transitive word-reference graph from the two runner entry points, `SmokeInstrumentation.kt` and `TestTasks.kt`.
7. Duplication: grep for `/sys`, `/proc`, `SharedPreferences`, atomic-write, GGUF open, and thermal-threshold code across layers; content diffs of same-named fixtures.
8. Permissions, `uses-native-library`, providers, Gradle dependencies, and resources: each checked for a code reference.

Caveats:

- Identifier counting is by name, so common names inflate "used". Unused results are a lower bound on dead code, and a count of 2 can still hide a dead chain (A calls B, A unused). Dead-chain detection was not automated.
- Extension functions were matched by name only after receiver stripping. An early pass mis-parsed `fun X.name` and reported false "unused" for `runGeneration`, `planParallel`, `plannedLoad`, `automaticLimits`, `fixedPrompt`, and `ModelStorage.import`; all are live (`NativeBackend.kt:67,71`, `ModelImport.kt:13`, `ModelLoadPlan.kt:40`, `ModelAutomaticLimits.kt:9` callers). Do not delete them.
- The Kotlin compile does not report unused imports or unused private members, so those were not measured for `android/`.
- No Gradle build was run. An APK build, lint, and the `androidTest` instrumentation cannot be verified by host checks, so any Gradle-visible change needs `bash tools/build-android.sh assembleDebug` (or the release equivalent) and a device run where stated.

## 2. Counts per kind

| Kind | Count | Notes |
|---|---|---|
| Dead: unused JNI external or export (both sides) | 2 pairs + 2 one-sided exports | D-01, D-02, D-03 |
| Dead: unreferenced native header or file | 2 (+1 bench, verify) | D-04, D-05 |
| Dead: test-only code in the product tree | 2 | D-06, D-07 |
| Dead: androidTest unreachable from either runner | 7 files | D-08 |
| Dead: androidTest task names with no caller | 6 names | D-09 (verify) |
| Dead: untracked empty directory | 1 | D-10 |
| Obsolete: compatibility or legacy reader | 6 | section 5; 4 must stay, 2 verify |
| Duplicate or parallel implementation | 10 clusters | section 6 |
| Compiler warnings, Android scope (from the host compile) | 3 | W-01..W-03 |
| Compiler warnings, out of Android scope | 5 | listed for completeness |
| Unused Android permissions | 0 | all 9 permissions have a code reference (section 7) |
| Unused Gradle dependencies | 0 | all 4 libraries used (section 7) |
| Unused resources (strings, drawables, colors, XML) | 0 | all referenced (section 7) |

## 3. Dead code, unused native exports, unused files

### D-01 Diffusion JNI exports with no caller (`nativeSupportsImage`, `nativeVersionName`)
- Kind: dead (pair).
- Evidence: declared `external` at `android/app/src/main/java/nodellm/android/DiffusionRuntime.kt:29-30`. Implemented at `native/diffusion-jni.cpp:67` and `:73`. Identifier count across all Kotlin is 1 (the declaration). No other Kotlin or tools reference. `nativeDevices` (line 31) and `nativeGenerate`, `nativeCancel` are used by `NativeDiffusionBackend.kt:58`.
- Risk: M (JNI; a Kotlin declaration and a C++ export must be removed together, or the external call fails at link time).
- Rerun: `bash tools/build-native.sh` (diffusion target, needs the SD build tree; `verify` where it builds), then `bash -c 'source tools/compiler-env.sh && compile_workspace'`, then the Gradle APK build.

### D-02 Orphan C++ export `nativeTrimKv` (no Kotlin declaration)
- Kind: dead (one-sided export).
- Evidence: `native/kv-memory-jni.cpp:29` defines `Java_nodellm_android_NativeBackend_nativeTrimKv`. No `nativeTrimKv` string in any Kotlin file (`grep -rn nativeTrimKv android` is empty). The adjacent `nativeKvResident` (line 23) is declared and used.
- Risk: M (JNI symbol; removal is harmless only if no Kotlin or tools reference by string). Rerun the native build and the native host checks in `tools/check-native.sh`.
- Verify: check whether a dynamic `RegisterNatives` table lists it. `grep -rn RegisterNatives native` was not run.

### D-03 Orphan C++ export `nativeRequestAbort` (no Kotlin declaration)
- Kind: dead (one-sided export), or a planned API.
- Evidence: `native/runtime-signals-jni.cpp:81` `Java_nodellm_android_NativeRuntimeJni_nativeRequestAbort`. `NativeRuntimeJni.kt` declares `nativeSetThermalBand`, `nativeTrim`, `nativeWorkerTids` but not `nativeRequestAbort`. The doc comment `native/abort-signal.hpp:4` describes "JNI nativeRequestAbort" as the abort path, so the intent may be live.
- Risk: H until the abort design is confirmed (abort is on the request-cancel path; a wrong removal breaks cancellation). Verify with the owner before any change. Rerun the abort host tests (`native/abort-signal-tests.cpp`).

### D-04 `native/lane-port.hpp` is never included
- Kind: dead (unreferenced header).
- Evidence: no `#include "lane-port.hpp"` anywhere in `native/`, `tools/`, `android/`, `test-fixtures/`. The only mention is a comment at `native/decode-port.hpp:4` ("a parallel lane implements it through the step group (lane-port.hpp)"). The file is 31 lines.
- Risk: L for the build. Deleting it means the comment at `decode-port.hpp:4` must be rewritten; the parallel-lane implementation it describes (`step-checkpoint`/`batch-group`) must be checked to see whether it is the real owner of that role.
- Rerun: `bash tools/check-native.sh`.

### D-05 Bench and probe sources outside every build
- Kind: dead (no build, no doc, no tool).
- `native/streaming-prefill-bench.cpp` (136 lines): zero references in CMake, tools, docs, or other sources (`grep -rF streaming-prefill-bench` finds only its own file). Risk: L.
- `native/draft-sim.cpp` (99 lines): referenced only by `native/draft-bench-util.hpp`, which is used by `native/draft-bench-llama.cpp`. That chain is referenced by `tools/ci/prepublish-allow.json` only. Verify: decide whether the draft-bench chain stays as a host tool.
- `native/gpu-selftest-bench.cpp` (17 lines): referenced only by `docs/inference-device.md`. Verify the doc's command before deletion.
- `native/wide-tile-probe.cpp` (32 lines): used by `tools/check-wide-spills.sh`. Keep (live tool).
- `native/batch-phone-bench.cpp` (87 lines): used by `tools/build-batch-phone-bench.sh`. Keep (live tool).
- `native/storage-bench.cpp` plus `storage-bench-io.hpp` and `storage-bench-pass.hpp`: built as a CMake target (`native/CMakeLists.txt`, shipped as `libstorage-bench.so` in debug APKs, excluded from release by `android/app/build.gradle.kts`) and compiled by `tools/streaming-host-tests.sh`. Keep, but see D-09 for the APK question.

### D-06 `classify_thermal` in C++ is test-only
- Kind: dead in the product (test-only).
- Evidence: `native/thermal-band.hpp:28` defines `classify_thermal`. Its only caller is `native/thermal-band-tests.cpp:8-16`. The product path classifies in Kotlin: `core/src/main/kotlin/nodellm/core/ThermalBand.kt:23` (`ThermalBands`, thresholds at lines 25-40). The C++ header keeps only `publish_thermal_band` (used by `runtime-signals-jni.cpp`) and `thermal_plan`.
- Risk: L for the product (the native test would lose its threshold check). Verify: if the duplicated thresholds are removed, the C++ test must move to a shared fixture, or the Kotlin tests must pin the same thresholds (see DUP-01).

### D-07 Test-only product code: `VisionProjectorProbe` and `CameraHost`
- `android/app/src/main/java/nodellm/android/VisionProjectorProbe.kt:18` (`VisionProjectorProbe` object): used only by `android/app/src/androidTest/.../VisionTask.kt:47-52`. Product code never calls it. Risk: M. Action: move to `androidTest` with `VisionTask`, or delete together with `VisionTask` (see D-09).
- `CameraCapture.kt:17` (`CameraHost` interface): the production implementation is the anonymous object at `CameraCapture.kt:76`. The interface is needed for injection, and the androidTest `CameraTask.kt:16` fake uses it. Keep (not dead). Listed here because the interface exists only for tests.

### D-08 androidTest classes not reachable from either runner
- Method: transitive word-reference graph from `SmokeInstrumentation.kt` and `TestTasks.kt` (the two entry points of the `nodellm.android.test` runner; `tools/device-smoke.py:118` and `tools/lan-smoke.py:58` invoke `SmokeInstrumentation`).
- Unreachable and unreferenced by any tool or doc (`grep -rlw` over `tools/`, `docs/`, `README.md`, `project instructions file` returns nothing):
  - `androidTest/.../SmokeStdout.kt`: zero references anywhere. Risk: L.
  - `RetentionTargetChecks.kt`, `RetentionTargetFixture.kt`, `RetentionTargetInstrumentation.kt`: no references outside themselves. `RetentionTargetInstrumentation` is a separate `Instrumentation` class that would have to be run with `am instrument -w ...`, and no tool or doc does that. Risk: L. Verify: `docs/` grep for "retention" in the Italian status files before deleting.
  - `VisualParityInstrumentation.kt`, `VisualSemanticInstrumentation.kt`: separate runner classes, zero references outside themselves (chat archives excluded). Risk: L. Verify: `chat/` is excluded from the repo, so ask the coordinator whether these were used for a past visual run.
- Separate runner, documented: `WorkLocksTargetInstrumentation.kt` is cited by `docs/work-locks.md:39` ("passed on installed V16"). Keep.

### D-09 androidTest task names with no caller
- Kind: obsolete or one-off (verify).
- `TestTasks.kt:14` lists `names` and dispatches in `TestTasks.kt:21-43`. No tool script sends `task=` values except `device` (5 callers), `verify`, `chat`, `slider`, `poolrace`, `knobs`, `vision`, `imagepreparer`, `visiontext`, `visionchat`, `visionreuse`, `visionlibrary`, `camera` (one caller each). No `tools/` script sends `bench`, `download`, `tuning`, `toolsprobe`, `compaction`, or `updateprobe`.
- Classes behind them: `BenchTask.kt`, `BenchEnv.kt` (11 references), `BenchStats.kt`, `BenchSmoke.kt`, `BackendBenchmark.kt`, `TuningWatch.kt`, `DownloadSmoke.kt`, `ToolsProbeTask.kt` (`compaction`, `updateProbe`), `ToolsProbeTask.kt`.
- Risk: M. These are dispatch branches in the instrumentation, and the device runs may still be done by hand with `am instrument -e task ...`; the docs (`status record`) record manual device runs. Verify each with `grep -n "task" docs/*.md` against the Italian status text before removal, and keep `BenchEnv` (it is the shared report writer).
- Note: `TuningWatch.kt` and `BenchYieldWatch` (product) are the tuning bench. See D-11.

### D-10 Untracked empty directory `include/llama.h`
- Kind: dead (leftover).
- Evidence: `include/` contains one empty directory `include/llama.h` (`find include` returns 2 entries). `git ls-files include` is empty, so git does not track it. No build reference: `native/CMakeLists.txt` uses `LLAMA_SOURCE_DIR` for headers.
- Risk: L. Verify: grep the tools for the literal `include/llama` before deleting.

### D-11 Tuning bench in the product tree
- Evidence: `android/app/src/main/java/nodellm/android/NativeTuningHost.kt:33` calls `BenchYieldWatch(yielding).during { NativeTuningJni.nativeBench(...) }`. `BenchYieldWatch.kt` (product, 40 lines) and `NativeTuningJni.kt` are used only by that. `native/tuning-jni.cpp` (136 lines) is in the product CMake library list and provides `nativeBench`. The only product caller of `NativeTuningHost` is `NodeRuntime`-level wiring (verify exact caller).
- Risk: M. Action: decide whether the tuning bench is a shipped master feature. If not, move the bench path (`BenchYieldWatch`, the `nativeBench` JNI, and `tuning-jni.cpp`'s bench functions) to the androidTest bench, which keeps it out of the release APK. Verify with the owner.

### D-12 Unused private field `networkWatch`
- Evidence: `android/app/src/main/java/nodellm/android/AndroidModelRepository.kt:16` `private val networkWatch = DownloadNetworkWatch(node.context) { ... }`. No read of `networkWatch` anywhere (identifier count 1). The constructor may register a `ConnectivityManager.NetworkCallback` as a side effect (`DownloadNetworkWatch.kt:21`), which would make the field a lifetime anchor, not dead code.
- Risk: M. Verify: read `DownloadNetworkWatch` init; if it registers in `init`, keep the instance alive in a named field and add a comment; if it does not, delete the field and the constructor call.

### D-13 Overrides listed by the identifier scan (kept)
- `ConnectionPool.kt:37` `closeAll`, `AndroidServer.kt:30` `createClientHandler`, `TlsIdentity.kt:60,62` `getAlgorithmIdentifier`/`getSignature`, and the WebView/Activity callbacks (`onBackPressed`, `onPageStarted`, `onCreateWindow`, `onMessage`, `onStartCommand`, `onViewAttachedToWindow`, etc.) are overrides of library interfaces. They have count 1 but are called by the framework. Keep. `closeAll` has no caller in `android/`; verify whether `ConnectionPool` implements a server interface that calls it (`grep -rn closeAll android`).
- `TokenSink.kt:11` `isCancelled` and `NativeLoadRequest.kt:23,27-28` (`cacheK`, `cacheV`, `mtpDraftRows`, `streamingReserve`) are read by name from native code (`native/slot-jni.cpp:20`, `native/load-request-jni.cpp:25-36`). Keep.

## 4. Native JNI cross-check, both directions

- Kotlin `external fun` declarations: 42 method names. Every one has a `Java_nodellm_*` export in `native/` or `include/`. No Kotlin external is missing its C++ side.
- C++ exports with no Kotlin declaration: `nativeTrimKv` (D-02, `kv-memory-jni.cpp:29`) and `nativeRequestAbort` (D-03, `runtime-signals-jni.cpp:81`).
- Kotlin externals with a C++ export and no Kotlin caller: `DiffusionRuntime.nativeSupportsImage` and `nativeVersionName` (D-01).
- Note: `native/CMakeLists.txt` builds `nodellm_sd` only when `SD_SOURCE_DIR` and `SD_BUILD_DIR` are passed. A default build therefore omits the diffusion JNI library, so the diffusion externals are resolved only by the image-capable build. Verify what `tools/build-native.sh` passes.

## 5. Obsolete compatibility paths (keep or verify)

| Id | Location | Reader | Keep or remove |
|---|---|---|---|
| O-01 | `core/src/main/kotlin/nodellm/core/RememberedModel.kt:56` (`LEGACY_KEY = "model-file"`) and `:20` | `RememberedModel.fileName()` | Keep. The key is not legacy in practice: `android/.../ModelSelection.kt:23-24` writes `model-file` and `model-name` as the live selection, and `ModelStorage.kt:136` reads it. The comment "a node upgraded from before this memory reads the earlier model-file key" is misleading and should be reworded. Risk: M (persisted preference). |
| O-02 | `android/.../NodePreferences.kt:16-32` (priority-endpoint/priority-client integer migration), `core/QueuePolicy.kt:13,19` (`legacyClient`, `legacyEndpoint`), `core/KeyRecordRepair.kt:21` | startup migration | Keep until every installed build has run it. The migration removes its own keys on success. Verify on the phone (no ADB this run): if `priority-endpoint:` and `priority-client:` keys are absent from the prefs, the reader can go in a later release. Risk: M. |
| O-03 | `core/src/main/kotlin/nodellm/core/NodeInstructions.kt:5,18` (`LEGACY` Italian default prompt, mapped to `DEFAULT`) | prompt mapping | Keep. A stored system prompt may still equal the old default. Risk: M. |
| O-04 | `gateway/.../CodeRunTool.kt:11-12,34-37` (`LEGACY` tool names `code.execute`, `python.execute`) | tool-call parser | Keep. Saved chat tool calls use these names. Risk: H (chat history). |
| O-05 | `core/.../ServerPorts.kt` (`migrate`), `NodePreferences.kt:9-14` (`port-schema` 2 and `port-custom`) | port migration (8443 to stable 8080) | Keep. The brief requires the migration, and it preserves an explicitly chosen port. Verify `port-schema` has a reader (only the write at `NodePreferences.kt:13` was seen). Risk: M. |
| O-06 | `gateway/.../PagedChatRoutes.kt:52` (`legacy(chat,...)`) | single-record chat reader | Keep. Unmigrated chats are stored inline (`ChatArchiveMessages.kt:5`). Risk: H. |
| O-07 | `core/.../ModelDescriptorRefresh.kt:21-22` (`descriptorVersion` refresh) | library refresh | Keep. `files/models/library.json` on the phone is at descriptorVersion 10; refresh is still needed while `ModelRegistry.DESCRIPTOR_VERSION` is higher. Risk: M. |

## 6. Duplicate and parallel implementations

### DUP-01 Thermal thresholds in Kotlin and C++
- Kotlin: `core/src/main/kotlin/nodellm/core/ThermalBand.kt:23-45` (`ThermalBands.raw`, `WARM_HEADROOM = 0.80` at line 25; `HOT`, `CRITICAL` thresholds and `STATUS_*` constants).
- C++: `native/thermal-band.hpp:28` (`classify_thermal`), tested by `native/thermal-band-tests.cpp:8-16` with the same boundaries (0.80, 0.95, 1.0).
- Problem: two copies of one policy. Only the Kotlin copy runs in the product (D-06).
- Action: keep the Kotlin classifier; pass the band to native as today. Delete the C++ classifier and move its boundary cases to a Kotlin check in `core/src/test` (which already has `ThermalBand`-related checks). Risk: L for the product, M for the test move. Rerun: `bash tools/check-native.sh`, the core checks, and a device thermal check (`tools/android_thermal_checks.sh`).

### DUP-02 MemAvailable parsing in three layers
- `android/app/src/main/java/nodellm/android/MemAvailable.kt:6-7` (Kotlin, `memAvailable()`).
- `native/streaming-budget.hpp:10` (`parse_mem_available`), used by `native/streaming-setup.cpp`.
- `native/kv-growth-guard.hpp:24-27` reads `/proc/meminfo` again with an `ifstream` and calls `parse_mem_available`.
- Action: keep `parse_mem_available` as the single native parser; make the KV guard call the shared reader (it already does for parsing). The Kotlin `memAvailable` is a separate measurement for the Android side. Risk: L. Rerun: `native/streaming-layout-tests.cpp` and `native/kv-growth-guard-tests.cpp` (host), then `tools/check-native.sh`.

### DUP-03 Two readers of `/sys/devices/system/cpu`
- `android/.../CpuReadings.kt:6-14` (diagnostics snapshot) and `android/.../SysfsCpuFrequencySource.kt:8-13` (topology provider for `NodeRuntime.kt:127`). Both read `online`, `cpufreq/cpuinfo_max_freq`, and `cpu_capacity` through `SysfsFiles.kt`.
- Action: have `CpuReadings` build its snapshot from `SysfsCpuFrequencySource.cores()` (or the reverse), so one walker serves both. Risk: M (diagnostics output shape). Tests: `gateway/src/test/kotlin/nodellm/android/CpuReadingsChecks.kt` and `CpuTopologyChecks.kt`.

### DUP-04 Atomic file writes in two stacks
- Platform: `android.util.AtomicFile` at `KeyStorage.kt:4,12`, `ModelStorageImport.kt:4,15`, `PrefixCacheSupport.kt`, `ModelDownload.kt`, `AppUpdateManager.kt`.
- Shared: `core/src/main/kotlin/nodellm/core/AtomicWrite.kt:15-39` (`write`, `commit`, `syncDirectory`), used by gateway persistence (`ConversationFiles.kt`, `KnowledgeBase.kt`, `PromptStore.kt`, `ModelSkills.kt`, `OwnedRecords.kt`, `McpServers.kt`, `UserWorkspace.kt`, `ActivityStore.kt`, `AttachmentStore.kt`) and by `ModelDownload.kt`.
- Action: move the Android-only writers (`KeyStorage`, `ModelStorageImport`, `PrefixCacheSupport`, `AppUpdateManager`) to `AtomicWrite`, or document why `AtomicFile` is required (it is the platform API with fsync semantics). Verify the durability difference (`syncDirectory`) before changing `KeyStorage`, which holds the key record. Risk: M. Rerun: core checks and the Android key-storage host checks (`tools/android_key_storage_checks.sh`).

### DUP-05 GGUF open and free in three native files
- `native/streaming-gguf.cpp:7-10` (`open_header`, a `unique_ptr` with `gguf_free`).
- `native/vision-projector.cpp:22` (`struct GgufDeleter`) and `:32` (`unique_ptr<gguf_context, GgufDeleter>`).
- `native/mtp-draft.cpp:13-14` (raw `gguf_context*`, freed by hand at the end of the function).
- Action: move `open_header`'s logic into one header (for example `native/gguf-file.hpp`, which exports `open_header` and a `GgufFile` alias). Replace `GgufDeleter` and the raw pointer in `mtp-draft.cpp` with it. Risk: L (pure RAII refactor; a leak in `mtp-draft.cpp` would be fixed as a side effect). Rerun: `native/mtp-draft-rows-tests.cpp`, `native/streaming-gguf-tests.cpp`, `tools/check-native.sh`.

### DUP-06 Native and Kotlin GGUF metadata readers
- Kotlin: `core/src/main/kotlin/nodellm/core/GgufMetadata.kt`, `GgufHeaderInput.kt`, `GgufByteSource.kt`, `ModelFiles.kt:10-13` (magic check), used by `HubModelHeader.kt` (remote range reads) and the registry.
- Native: `native/streaming-gguf.cpp` (`read_tensor_ranges`, `read_graph_block_count`), `mtp-draft.cpp` (`gguf_has_mtp_head`), `vision-projector.cpp:31-40` (`read_metadata`). Each reads `general.architecture` and `*.block_count` keys.
- Action: not a single reader (Kotlin reads a remote or file stream; native uses llama's API), so do not merge. Only share the key-name constants: `"general.architecture"` and `".block_count"` are typed in at least four native places. Risk: L. Verify the constants list before editing.

### DUP-07 Copy-pasted host fixtures under `test-fixtures/`
- Same basename, different content (diff line counts from the audit):
  - `Context.kt` in `android-key-storage-host`, `android-model-storage-host`, `android-shutdown-host` (3 copies; 3 to 5 changed lines between pairs).
  - `AtomicFile.kt` in `android-key-storage-host` (19 lines) and `android-model-storage-host` (12 lines); 23 changed lines between them.
  - `Log.kt` in `android-model-storage-host` and `android-shutdown-host` (4 changed lines).
  - `TransportStubs.kt` in `android-response-host` and `android-tls-host` (7 changed lines).
  - `android-tls-host/legacy/AndroidServer.kt` duplicates the real `AndroidServer.kt` behind an older API. It is referenced by `tools/android_tls_checks.sh:35`, so keep until that check is retired.
- Action: one `test-fixtures/android-common/` set of stand-ins (Context, Log, AtomicFile, TransportStubs) with per-suite overrides only where a suite truly differs. Risk: L (test-only). Rerun: each `tools/android_*_checks.sh` that uses those fixtures (`android_key_storage_checks.sh`, `android_model_storage_checks.sh`, `android_response_checks.sh`, `android_shutdown_checks.sh` via `tools/shutdown_checks.sh`, `android_tls_checks.sh`, `android_webview_checks.sh`, `android_thermal_checks.sh`).

### DUP-08 `FixedPromptStandIn` copies a production function signature
- `test-fixtures/android-model-storage-host/FixedPromptStandIn.kt:6` replaces `NodeRuntime.fixedPrompt` (production: `android/.../FixedPromptEstimate.kt:22`) with a constant `FixedPromptCount(1204, false)`, and marks parameters `@Suppress("UNUSED_PARAMETER")`. The stand-in is test-only and needed for the host compile.
- Action: keep the stand-in, but drop the three unused parameters' `@Suppress` by passing the real ones through, so a signature change breaks the test at compile time. Risk: L.

### DUP-09 SharedPreferences accessor boilerplate
- Eight stores, each with `edit()...commit()` plus `check(...)`: `NodePreferences.kt` (node-config), `ModelRemembered.kt:10,16` (`PreferenceStore`), `ParallelRequestsSetting.kt:12`, `InferenceDeviceSetting.kt:11`, `SandboxLanguageSettings.kt:12-15`, `GpuBackend.kt:26-33` (probe marker), `GpuDevice.kt:34-47` (loading marker), `NativeDiffusionBackend.kt:106` (`DiffusionSelfTest` verdicts), `EncryptedSecret.kt:15-30` (separate `tool-secrets` file), `AppUpdateManager.kt:27`.
- Action: one typed `NodeStore` helper (get/put/remove with the commit check) and migrate the stores one at a time. Risk: M (every key stays the same string; a helper that changes `commit` to `apply` would change durability). Keep the key names unchanged.

### DUP-10 Self-test verdict stores (GPU, diffusion)
- `GpuBackend.kt:26-33` (`MARKER`, build string), `GpuDevice.kt:34-47` (`LOADING` sha), and `NativeDiffusionBackend.kt:35-47,106` (`DiffusionSelfTest.cached/store/clear`) keep the same three-part record: a build or name key, a verdict, and a clear on failure. The GPU self-test (`native/gpu-selftest.cpp`, 100 lines) reports the same verdict shape.
- Action: one `SelfTestVerdicts` store keyed by backend name (shared with DUP-09). Risk: M (persisted verdicts; a key-format change re-runs the GPU self-test on upgrade, which is safe but must be stated). Rerun: the GPU host checks and `tools/android_model_storage_checks.sh` (diffusion lifetime).

Other duplicates noted (not in the top 10): two `NativeTuningJni`/`BenchYieldWatch` polling loops, and BenchSmoke/BenchTask/BenchStats/BenchEnv report-writing in the androidTest tree (report JSON is written in `TestTasks.kt` and again in `BenchEnv.writeReport`).

## 7. Manifest, permissions, Gradle, resources

Permissions (all used):

| Permission or entry | Code that uses it |
|---|---|
| INTERNET | HTTPS server (`AndroidServer.kt`) and Hugging Face client (`HubHttp.kt`). Not every call site was traced. |
| ACCESS_NETWORK_STATE | `NetworkStatus.kt` (`ConnectivityManager`), `DownloadNetworkWatch.kt` |
| POST_NOTIFICATIONS | `MainActivity.kt` (`requestPermissions` on API 33+), `EventNotifier.kt` channels |
| FOREGROUND_SERVICE | `NodeService.kt:startForeground` |
| FOREGROUND_SERVICE_SPECIAL_USE | `NodeService` manifest `foregroundServiceType="specialUse"` and its `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` |
| WAKE_LOCK | `WorkLocks.kt` (`PowerManager.WakeLock`) |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | `AndroidNodeControl.kt` (`Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) |
| REQUEST_INSTALL_PACKAGES | `AppUpdateManager.kt:85-93` (`ACTION_MANAGE_UNKNOWN_APP_SOURCES`, then the package-archive intent) |
| `<queries>` IMAGE_CAPTURE | `CameraCapture.kt` (no CAMERA permission is declared, as intended) |
| `uses-native-library libOpenCL.so` (optional) | `GpuBackend.kt` (OpenCL module) |
| Providers `SharedFileProvider`, `CaptureFileProvider` | `FileExporter.kt`, `AppUpdateManager.kt`, `CameraCapture.kt` |
| Services `SandboxService` (isolated `:sandbox`), `BrowserService` (`:browser`) | `SandboxClient.kt`, `BrowserDriver.kt` |

Gradle dependencies (all used): `gson` (pervasive in core, gateway, and Android), `nanohttpd` (5 Android files), `bcpkix-jdk18on` (`TlsIdentity.kt`, the certificate builder), `pdfbox-android` (`AndroidAttachmentPreparer.kt`, PDF text extraction). Note: `build.gradle.kts` excludes `org.bouncycastle` from pdfbox because bcprov 1.86 is already present; that is intentional. The `storage-bench` exclusion for release is at `build.gradle.kts` (`onVariants(selector().withBuildType("release"))`).

Resources (all used): `res/values/strings.xml` (`dialog_ok`, `dialog_cancel`, used by `PageDialogs.kt:22,24`), `res/values/icon_colors.xml` (`node_icon_background`, used by `mipmap-anydpi-v26/ic_launcher.xml`), `drawable/node_icon.xml` (`EventNotifier.kt:56-57`, `NodeService.kt:21`), `drawable/node_icon_mono.xml` (monochrome launcher icon), `xml/data_extraction_rules.xml` (manifest). No legacy `mipmap-*` PNGs are present, which fits `minSdk` 26.

Compiler warnings in Android scope (from the host compile):

- W-01 `android/app/src/main/java/nodellm/android/DownloadTransfer.kt:75:23`: "condition is always 'false'". Verify: the expression at line 75 (`if (!valid || range == null)`) is a `valid` value that is always false for the range path, so the branch may be dead. Read the enclosing function before changing it; this may be a real download bug.
- W-02 `android/app/src/main/java/nodellm/android/HubHttp.kt:10:23`: deprecated `URL(String)` constructor. Replace with `URI(...).toURL()` (no behavior change).
- W-03 `android/app/src/main/java/nodellm/android/HubHttp.kt:22:24`: deprecated `URL(URL, String)` constructor. Same fix.

Out-of-scope warnings from the same compile (for the other auditors): `gateway/src/test/kotlin/nodellm/gateway/ProjectArchiveRejectChecks.kt:11:52` (always-true instance check), and deprecated `URL(String)` in `host/src/test/kotlin/nodellm/android/DownloadChecks.kt:10,25`, `DownloadRetryFixtures.kt:44`, `HeaderChecks.kt:37`.

Not measured: unused imports and unused private members in `android/` (the Kotlin compiler does not report them by default), lint results, and resource-shrinking results.

## 8. Safest deletions (15 candidates, ordered by risk)

Items 1-9 have no open evidence gap. Items 10-15 need the one verify step noted.

| # | Path (line) | Action | Risk | Rerun |
|---|---|---|---|---|
| 1 | `androidTest/.../SmokeStdout.kt` | delete (zero references) | L | `assembleDebugAndroidTest` |
| 2 | `androidTest/.../RetentionTargetChecks.kt`, `RetentionTargetFixture.kt`, `RetentionTargetInstrumentation.kt` | delete the three files together | L | `assembleDebugAndroidTest` |
| 3 | `androidTest/.../VisualParityInstrumentation.kt`, `VisualSemanticInstrumentation.kt` | delete (separate runners, no tool or doc) | L | `assembleDebugAndroidTest` |
| 4 | `native/lane-port.hpp` | delete; rewrite the comment at `native/decode-port.hpp:4` | L | `tools/check-native.sh` |
| 5 | `include/llama.h/` (empty directory) | delete | L | `git status` only |
| 6 | `native/streaming-prefill-bench.cpp` (no references at all) | delete | L | `tools/streaming-host-tests.sh` |
| 7 | `native/thermal-band.hpp:28` `classify_thermal` and its test lines `native/thermal-band-tests.cpp:8-16` | delete, after the Kotlin threshold check exists (DUP-01) | L | `tools/check-native.sh` |
| 8 | `android/.../AndroidModelRepository.kt:16` `networkWatch` (verify side effect) | delete only if `DownloadNetworkWatch` has no init side effect (D-12) | M | Android host download checks |
| 9 | `native/experimental/hexagon-v68-8bb3cf0.patch` (not in any build; docs mention Hexagon in `docs/gpu-acceleration.md`, `docs/decode-speed.md`; wording to be checked) | delete; update the docs references | L (build), M (docs) | docs check only |
| 10 | `native/gpu-selftest-bench.cpp` (17 lines, docs reference only) | delete after the docs command is updated | L | docs check |
| 11 | `native/draft-sim.cpp` with `native/draft-bench-util.hpp` and `native/draft-bench-llama.cpp` (bench chain) | delete the chain if the draft-bench tool is retired (verify with the owner) | M | `tools/ci/prepublish-allow.json` update |
| 12 | `android/.../VisionProjectorProbe.kt` (D-07) | move to androidTest with `VisionTask`, or delete with it | M | `assembleDebugAndroidTest` |
| 13 | androidTest `BenchSmoke.kt`, `BackendBenchmark.kt` (D-09) | delete after the docs check (BenchSmoke has one doc reference) | M | `assembleDebugAndroidTest` |
| 14 | androidTest `ToolsProbeTask.kt` task branches `compaction`, `updateprobe` (`TestTasks.kt:40-41`) | delete the branches after the docs check | M | `assembleDebugAndroidTest` |
| 15 | `native/diffusion-jni.cpp:67-76` and `DiffusionRuntime.kt:29-30` (D-01, as one change) | delete the pair | M | native build with `SD_SOURCE_DIR` and `SD_BUILD_DIR`, then the Gradle APK build |

Not on the list, despite being unused on a first read: the JNI exports `nativeTrimKv` and `nativeRequestAbort` (D-02, D-03), which need a native build and a design check, and the `legacy` readers in section 5, which hold persisted data.

## 9. Ten most valuable de-duplications

1. DUP-01 Thermal thresholds: keep the Kotlin classifier, delete the C++ copy (removes a drift risk on the thermal back-off path).
2. DUP-07 Host fixtures: one shared `Context`, `Log`, `AtomicFile`, and `TransportStubs` set (removes about 9 copy-pasted files and the drift between them).
3. DUP-04 Atomic writes: route Android persistence through `core/AtomicWrite` where durability matches (fewer write paths to audit for corruption).
4. DUP-09 Preference accessors: one typed store helper for the eight SharedPreferences users.
5. DUP-03 CPU sysfs readers: one walker for diagnostics and topology.
6. DUP-02 MemAvailable: one native parser shared by the streaming budget and the KV guard.
7. DUP-05 GGUF open and free: one RAII header used by `streaming-gguf.cpp`, `vision-projector.cpp`, and `mtp-draft.cpp`.
8. DUP-10 Self-test verdicts: one store for the GPU and diffusion verdicts.
9. DUP-08 Fixed prompt stand-in: pass parameters through so signature changes break at compile time.
10. DUP-06 GGUF key constants: one shared list of `general.architecture` and `.block_count` names in native code.

## 10. Verification commands and the phone

Rerun after any deletion:

- Host native: `bash tools/check-native.sh` (includes the native host tests, the sqlite and lua host builds, and the `sqlite-host-*.c` glob).
- Host Kotlin compile: `NODELLM_HOST_JAR=build/cleanup-audit-b/host.jar bash -c 'source tools/compiler-env.sh && compile_workspace'`.
- Android: `bash tools/build-android.sh assembleDebug` (required for D-01, D-07 through D-09, and every androidTest deletion; this cannot be verified by host checks).
- Android host fixtures after DUP-07 and DUP-08: `tools/android_key_storage_checks.sh`, `tools/android_model_storage_checks.sh`, `tools/android_response_checks.sh`, `tools/android_tls_checks.sh`, `tools/android_webview_checks.sh`, `tools/android_thermal_checks.sh`, `tools/shutdown_checks.sh`.

Phone: no ADB was used in this audit. Any item that changes runtime behavior (DUP-01, DUP-02, DUP-03, DUP-04, DUP-09, DUP-10, D-01, D-12) needs an on-device check after the APK build, with the phone's current state recorded. Do not run `am instrument` while NodeLLM is in front and awake (`tools/instrument_guard.py`).

## 11. Items still open

- Verify the bench-task names (D-09) and the tuning bench (D-11) against the Italian status records in `status record`, which were not read line by line.
- Verify whether the phone's preferences still contain the legacy priority keys (O-02) and the `port-schema` reader (O-05). This needs the phone, which was not used.
- Confirm with the owner the fate of `nativeRequestAbort` (D-03) and the draft-bench chain (item 11).
- Native dead-chain detection (a function used only by another dead function) was not automated; `tools/llm-profiler/` and the vendored `native/third_party/` trees were not audited for dead code.
- Unused imports and private members in `android/` need a Kotlin lint pass with unused-symbol inspection; this audit does not claim a complete list.

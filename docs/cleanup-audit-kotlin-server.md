# Cleanup audit: Kotlin server modules (read-only)

Status: audit only. No source, test, or configuration file was edited. Findings are candidates for a later agent, each with evidence and a risk level. Items marked `verify` need a check before any deletion.

## 1. Scope and method

Scope: `core/src/main` (126 files, 5,477 lines), `gateway/src/main` (312 files, 15,877 lines), `host/src/main` (17 files, 829 lines). `src/` is the native llama.cpp tree (C/C++, no Kotlin) and was not audited for dead code. Android sources were read only where they reference server symbols; Android findings are listed separately.

Evidence used:

1. Private compile: `NODELLM_HOST_JAR=build/cleanup-audit-a/host.jar bash -c 'source tools/compiler-env.sh && compile_workspace'`. Exit 0, 52 s. Log: `/tmp/claude-1000/s/789039825778/scratchpad/compile.log`. The jar lives under `build/cleanup-audit-a/`.
2. Declaration scan: 4,025 top-level and member declarations (`fun`, `class`, `object`, `val`, `typealias`, `interface`) collected from the server modules. Each name was counted across all `.kt`, `.kts`, `.js`, `.mjs`, `.py`, `.sh`, `.java` files of the repo, excluding `build/`, `.gradle-home/`, `.tools/`, `chat/`, `vault/`. Comment-stripped counts were used for `fun` declarations.
3. Scripts (scratchpad only): `/tmp/claude-1000/s/789039825778/scratchpad/{decls,code_refs,nocomment,private_unused,imports,checks,routes,webref}.py`.
4. Route audit: 307 slash-prefixed string literals from `gateway/src/main` and `host/src/main`, matched against `web/`, `android/app/src/main`, `docs/`, `tools/`, and test sources.
5. `tools/kotlin-checks.txt` and `tools/kotlin-checks-serial.txt` checked against source file names.

Limitations: reference counting is by name. Common names (`get`, `value`, `name`) inflate "used" counts, so unused-symbol results are a lower bound for dead code. Overrides of library interfaces (SAX `DefaultHandler`, `LexicalHandler`) look unused and were checked manually. Reflection and Gson field binding were not analysed; no data class field was judged dead.

## 2. Counts per kind

| Kind | Count | Notes |
|---|---|---|
| Unused member, no caller anywhere (production or tests) | 2 members (4 declarations) | F-01 |
| Unused import | 1 | F-02 |
| Unreachable code under `@Suppress` | 1 | F-03 |
| Private function never called in its file | 0 | scan of all `private fun` |
| Commented-out code | 0 | regex scan for `//` followed by code keywords |
| TODO / FIXME in server main | 0 | the one hit is a false positive (`\uXXXX` text) |
| `@Deprecated` in server main | 0 | |
| Symbols used only by tests (production dead) | 8 | section 4 |
| Dead endpoint | 1 | E-01 |
| Obsolete compatibility, kept (stored data or live migration) | 9 | section 5, do not delete |
| Duplicate or parallel-implementation clusters | 12 | section 6 |
| Compiler warnings, server scope (incl. tests) | 5 | W-01..W-05; 3 more are Android (out of scope) |
| Checks registry entries | 394 | 0 unresolved, 0 duplicates; the serial list is filtered by the runner, not duplicated |

Compiler warnings from the private compile (all 8; the log has no unused-parameter or unused-variable warnings in the server modules):

- `gateway/src/test/kotlin/nodellm/gateway/ProjectArchiveRejectChecks.kt:11:52` check for instance is always true (W-01)
- `host/src/test/kotlin/nodellm/android/DownloadChecks.kt:10:96`, `:25:108`; `DownloadRetryFixtures.kt:44:24`; `HeaderChecks.kt:31:55`: deprecated `URL(String)` constructor (W-02..W-05)
- Out of scope (Android): `android/.../DownloadTransfer.kt:75:23` condition always false; `android/.../HubHttp.kt:10,22` deprecated `URL` constructors.

## 3. Findings: dead code and unused symbols

### F-01 Unused MCP client methods `readResource` and `getPrompt`
- Kind: unused member (interface default plus client override, 4 declarations).
- Evidence: `gateway/src/main/kotlin/nodellm/gateway/McpClient.kt:12` (interface `McpConnection`: `readResource`, `getPrompt` with `error(...)` defaults); overrides at `:36-38` (`readResource`) and `:41` (`getPrompt`). Repo-wide search for `.readResource(` and `.getPrompt(` finds no caller in code, tests, or web. The server-side `resources/read` handler lives in `McpServer.kt:40` and is independent.
- Risk: M (MCP interface surface; the server side must keep working).
- Tests: `MissingToolsChecks` (MCP resource/prompt listing), then the MCP checks in `gateway/src/test`.

### F-02 Unused import
- Kind: unused import. `gateway/src/main/kotlin/nodellm/gateway/McpClient.kt:5` `import com.google.gson.JsonParser` (no reference in the file body). Risk: L. Tests: compile only.

### F-03 Dead statement after an infinite loop
- Kind: unreachable code. `gateway/src/main/kotlin/nodellm/gateway/JobAdmin.kt:25` `@Suppress("UNREACHABLE_CODE") null` after a loop that only returns or waits. The suppression hides the fact that the trailing expression is unreachable.
- Risk: L. Fix by restructuring the function to return from the loop (`verify` exact loop head at `JobAdmin.kt:10-25` before editing). Tests: `JobAdmin`-related checks (`nodellm.gateway.JobAdmin*`), queue wait tests.

### Symbols used only by tests (production dead)

Each entry lists the production check performed (no caller in `core/src/main`, `gateway/src/main`, `host/src/main`, `android/app/src/main`, `web/`, `tools/`).

| ID | Symbol (file:line) | Tests that keep it alive | Risk | Note |
|---|---|---|---|---|
| T-01 | `object RequestLexicon` (`core/.../RequestLexicon.kt:7-19`, `requests()`) | `TurnComplexityChecks`, `ApiEnglishChecks` | M | Superseded by `ShortTurnLexicon` in `TurnComplexity.kt`. `verify` the product rule before deleting. |
| T-02 | `object KvAuto` (`core/.../KvAuto.kt:8-`, `choose()`) | `KvAutoChecks` (whole file) | H | Documented as an opt-in master setting in the file's KDoc and in `docs/automatic-limits.md:482`, but no settings path calls it. Feature decision needed (unwired vs. dead). |
| T-03 | `PriorityLevel.legacyEndpoint` (`core/.../QueuePolicy.kt:18-19`) | `QueueChecks.kt:56-58` | L | Its sibling `legacyClient` is live (`KeyRecordRepair.kt:21`). `verify` whether endpoint priorities stored as raw numbers are repaired elsewhere; if not, this is a gap, not dead code. |
| T-04 | `LoadMarker.noteInterruption` (`core/.../LoadMarker.kt:49`) | `LoadMarkerChecks.kt:28-33`, `test-fixtures/android-model-storage-host/RememberedWakeChecks.kt:34` | M | Production uses `takeInterrupted` (`LoadMarker.kt:35-38`), which increments the streak in the same transaction. `noteInterruption` is an older overload with the same effect. Fixture must be rewritten to use `takeInterrupted`. |
| T-05 | `SamplingSettings.withSpeedTopK` (`core/.../SamplingSettings.kt:41`, `SPEED_TOP_K` at `:43`) | `PresetChecks.kt:20-21` | M | Described as "opt-in speed preset"; no caller. `verify` against `status record` before removing the preset. |
| T-06 | `ThreadPlanning.exceedsPerformanceCores` (`core/.../ThreadPlanning.kt:38`) | `CpuTopologyChecks.kt:51-52` | L | No production caller. |
| T-07 | `ImageEngine.trackedWorkCount` (`gateway/.../ImageEngine.kt:87`) | `ImageEngineChecks.kt:46` | L | Internal test hook; replace the check with a public observable. |
| T-08 | `UserWorkspace.deleteFamily` (`gateway/.../UserWorkspace.kt:143`) | `ChatBranchChecks.kt:43`, `ChatTitleChecks.kt:44` | M-H | The live family DELETE route (`ChatBranchRoutes.kt:23-25`) calls `storage.family(...)` and `runs.removeChat(...)` instead. `deleteFamily` is a parallel implementation with different cleanup. Decide which one is correct, then delete the other (see D-12). |

Also checked and NOT dead (false positives of the name scan): `SkillRoutes.customize` (called at `SkillRoutes.kt:69`), `ContextTransportOverflow` (thrown at `ContextTransport.kt:13`), `removeOrphanRuns` (called from `android/.../NodeRuntime.kt:95`), `NodeInstructions.effective` (called from `android/.../ModelStorage.kt:62`), `ModelSwapFailure`, `IssuedKey`, `OrphanRunSweep`, `ActivityBucket`, `AppUpdatePolicy.isNewer`, `McpClient.parseResources/parsePrompts`, `ImageExif.tiff`, `ChatSearchTool.originalIndex`, `ConversationFinalGate.isCorrection`.

### False positives from the first name scan (do not delete)
- `gateway/.../SafeXml.kt:58-64` `startDTD`, `endDTD`, `startEntity`, `endEntity`, `startCDATA`, `endCDATA`: required overrides of `org.xml.sax.ext.LexicalHandler` on `DoctypeRefusal`.
- `gateway/.../DocumentText.kt:41,43,47` `resolveEntity`, `startElement`, `endElement` and `gateway/.../MiniCpmXmlCall.kt:45` `fatalError`: overrides of `DefaultHandler`.
- `gateway/.../AttachmentContext.kt:88` `emitParagraph`: an extension function on `SequenceScope<String>`; the scan parsed its name wrong.

## 4. Dead endpoints

### E-01 `/api/admin/sandbox-languages` (GET list, PUT per language)
- Evidence: declared in `gateway/src/main/kotlin/nodellm/gateway/SandboxAdminRoutes.kt:5-22` and dispatched from `AdminRoutes`. No caller in `web/` (the web client uses only `/api/sandbox/languages`, `web/sandbox-languages.js`), in `android/app/src/main` (Android stores sandbox language switches in `SandboxLanguageSettings.kt` via preferences), in `tools/` (`sandbox_languages_checks.mjs` imports `web/sandbox-languages.js`), or in `docs/api.md`.
- Risk: M. `verify` that no native-channel or external consumer uses the path before removal; the file comment says "native channel only".
- Tests: `tools/sandbox_languages_checks.mjs`, `SandboxRegistryChecks`, `AdminChecks`.

Documentation gap (not dead, not a deletion): `POST /v1/images/generations` appears in `status record` but not in `docs/api.md`. Route literal is live (`gateway/src/main`). Fix the docs, do not delete.

Route literals checked and live: all `/api/admin/models/download/{pause,resume,cancel}` (the web client builds them from a template in `web/model-download.js:17`); CSS and font asset mappings in `WebAssets.kt` are all referenced from `web/*.css` or `web/*.js`. No web asset is unreferenced.

## 5. Obsolete compatibility: keep unless a migration exists

These look legacy but either read stored user data, are still written by a migrated path, or are called in production. Do not delete them in a cleanup pass.

| ID | Symbol | Why it stays |
|---|---|---|
| C-01 | `NodeInstructions.LEGACY` and `effective()` (`core/.../NodeInstructions.kt:5,18`) | Live: `android/.../ModelStorage.kt:62` maps a stored old default prompt to the current one. |
| C-02 | `RememberedModel.LEGACY_KEY = "model-file"` (`core/.../RememberedModel.kt:20,37,56`) | Read as fallback and cleared on delete; stored preference data. |
| C-03 | `CodeRunTool.LEGACY` (`gateway/.../CodeRunTool.kt:11-12,34`) | Old tool names `code.execute`, `python.execute` may be in saved chat history; `ConversationClaims.kt:13` depends on them. |
| C-04 | `PriorityLevel.legacyClient` (`core/.../QueuePolicy.kt:13-16`) | Live: `KeyRecordRepair.kt:21` repairs stored raw 0..100 key values. |
| C-05 | `ServerPorts.migrate` (`core/.../ServerPorts.kt:5`) | Live migration of the old 8443 default to 8080 (required by the project instructions). |
| C-06 | `LoadMarker.startedAtMillis` null branch (`core/.../LoadMarker.kt:3`, `LoadRecovery.kt:33`) | Marker records written by an older build; stored state. |
| C-07 | Empty-body client admin request (`gateway/.../ClientAdminRoutes.kt:75`) | Documented compatibility for older clients. |
| C-08 | Legacy automatic chat titles (`gateway/.../HistoryFormat.kt:66`, `WorkspaceSummary.kt:40`) | Preserves stored multiline titles. |
| C-09 | Legacy conversation journal limit (`gateway/.../ConversationManifest.kt:59`) | Guards stored journals. |

## 6. Duplication clusters

Each cluster lists every copy and a proposed single home. Counts come from the scans in section 1.

### D-01 Durable atomic write, four implementations
- Copies: `core/src/main/kotlin/nodellm/core/AtomicWrite.kt:15-43` (durable: temp, fsync, rename, directory fsync; the canonical implementation, about 16 production callers); `host/src/main/kotlin/nodellm/host/AtomicFiles.kt:8-23` (no fsync, no directory sync, extra POSIX-permission branch, used by `host/.../DevServer.kt:25,49`); `gateway/.../KnowledgeBase.kt:95-99` (private `atomic`: mkdirs then `AtomicWrite.write`); `gateway/.../AttachmentStore.kt:145-149` (same wrapper).
- Proposed home: `AtomicWrite.write(target, bytes, failure, createParents = true, restrict: ((File) -> Unit)? = null)`. `AtomicFiles` is deleted; the POSIX-permission step becomes the `restrict` callback. Behavioural change: the dev key write gains an fsync; acceptable for a dev-only file.
- Tests: `AtomicWriteChecks`, `DevServer`/host checks, `KnowledgeBase` and attachment checks.

### D-02 User-scoped directory name from SHA-256 of the user ID, seven copies
- Copies: `gateway/.../ConversationStore.kt:15`, `KnowledgeBase.kt:21`, `PromptStore.kt:20`, `UserWorkspace.kt:51`, `ActivityStore.kt:20`, `AttachmentStore.kt:29`; `PromptCacheOwner.kt:7` (variant that returns the hex digest used as an owner key); `ProjectBase.kt:16` (`sha256` returns raw bytes, name clashes with the hex variants).
- Proposed home: `core` `OwnerKey.directoryName(user: String): String` (hex SHA-256 of UTF-8 bytes). These names are on-disk paths: the output must stay byte-identical. Add a golden test before changing callers.
- Risk: M (on-disk paths). Tests: `UserPurgeChecks`, `ConversationStore` checks, `ActivityChecks`, `PromptLibrary` checks.

### D-03 SHA-256 hex helper, about 25 copies
- Copies (main only): 23 `MessageDigest.getInstance("SHA-256")` sites and 25 `"%02x"` hex formatters, e.g. `core/.../KeyRegistry.kt:147`, `TuningKey.kt:15`, `PrefixSignature.kt:30`, `ModelTools.kt:79` (private), `GpuSelfTest.kt:8`, `SkillLibrary.kt:63`, `ModelRegistry.kt:130`; `gateway/.../ChatSearch.kt:27`, `HistoryTransfers.kt:57` (`sha`), `ToolRun.kt:28`, `Attachments.kt:54`, `ProjectTransfers.kt:93` (`sha256`), `ConversationProgress.kt:54` (`digest`), `ToolConsent`-adjacent sites, `AttachmentStore.kt:128-129`.
- Proposed home: `core` `Sha256.hex(bytes: ByteArray)` and `Sha256.hex(text: String)`. Replace all copies; keep the `ProjectBase.sha256` raw-bytes variant only if a caller needs bytes (`verify`).
- Risk: L-M (output encoding must be identical). Tests: `ToolRun`, `HistoryTransfer`, `ProjectArchive`, `Attachment` checks.

### D-04 64-hex and model-file-name regexes
- Copies: `core/.../KeyRegistry.kt:29` `Regex("[0-9a-f]{64}")`; `ModelRegistry.kt:41` `[a-f0-9]{64}`; `ModelRegistry.kt:40,58,113,114` `model-[a-f0-9-]+\.gguf` (4 times in one file); `ProjectorLinks.kt:27` `[a-f0-9]{64}`; `TuningCache.kt:40` `KEY_PATTERN`. Eight regex literals with `{64}` in total.
- Proposed home: `core` `Sha256Text.isHex(text)` and a `ModelFileNames.PATTERN` constant. Also: `KeyRegistry` uses `0-9a-f`, others `a-f0-9` (same set, different order); normalise.
- Risk: L. Tests: `ModelRegistry`, `KeyRegistry`, `ProjectorChecks`, `TuningCacheChecks`.

### D-05 Word splitting regex, three copies (plus RequestLexicon)
- Copies: `core/.../TimeQuestion.kt:10` `Regex("[^\\p{L}]+")`, `RequestLexicon.kt:18` (same; see T-01), `GuidanceEcho.kt:11` `[^\p{L}\p{N}]+`, `ShortTurnLexicon.kt:48` `[^\p{L}\p{Nd}]+`.
- Proposed home: `core` `Words.split(text, letters: Boolean/digits policy)` used by all four. Compile each regex once (today `TimeQuestion` and `RequestLexicon` compile per call inside a hot path).
- Risk: L-M (tokenisation shared by turn routing). Tests: `TurnComplexityChecks`, `TurnTailLanguageChecks`, `GuidanceEchoChecks`.

### D-06 Clock defaults, 18 copies of one pattern
- Copies, wall clock: `core/.../KeyRegistry.kt:17`, `gateway/.../ToolBroker.kt:9`, `BrowserSessions.kt:8`, `TuningRunner.kt:11`, plus 6 more `System::currentTimeMillis` defaults (10 total by grep).
- Copies, monotonic: `core/.../PriorityScheduler.kt:13`, `CpuTopologyProvider.kt:8`, `gateway/.../AutoTuner.kt:20`, `core/.../ParkedModelWake.kt:19` (`nanoTime`), `RequestRateLimiter.kt:56` (`nanoClock`), plus 8 `nanoTime() / 1_000_000` expressions in total.
- Proposed home: `core` `object Clocks { val wallMillis: () -> Long; val monotonicMillis: () -> Long }`; constructors default to these. Keeps tests' injected clocks unchanged.
- Risk: L. Tests: scheduler, tool broker, rate limiter, auto-tuner checks.

### D-07 Request body limit and parse path
- Copies: `gateway/.../JsonInput.kt:7` `objectFrom(body, maximumBytes = 65_536)`; `gateway/.../JsonFields.kt:6` `maximumBytes: Int = 65_536` with its own parse; 31 literal `65_536`/`65536` occurrences in server main (grep).
- Proposed home: `JsonInput.DEFAULT_MAXIMUM_BYTES` constant; `JsonFields` delegates to `JsonInput.objectFrom`. Keep the per-route limits that differ (verify each literal).
- Risk: L-M. Tests: `RequestBodyLimitChecks`, `HttpHardeningChecks`.

### D-08 JSON reader helpers, overlapping objects
- Copies: `JsonInput` (25 callers), `StrictJson` (10 callers, `parse`/`walk` with depth), `JsonFields` (22 callers), `WholeNumber` (11 callers), `VisualJsonInput` (2), `JsonDepth` (depth limit), plus per-route parsers `MessagesJson`, `ResponsesJson`, `CompletionJson`, `ModelJson`, `SamplingJson`, `HistoryJson`.
- Proposed home: one reader API: `JsonInput` (bytes to object, limits, depth) with `JsonFields` as a thin field-reader over it, and `WholeNumber` as the only numeric coercion. `VisualJsonInput` folds into `JsonInput`.
- Risk: M (many callers; field error texts are API contract, keep messages). Tests: `JsonInput`-related checks, `ApiBodyPreviewChecks`, `StrictJson` fuzz checks.

### D-09 Admission and master-first scheduling, parallel implementations
- Copies: `core/.../PriorityScheduler.kt:30-36` (`submit`: master-first, `QueuePolicy` limits from configuration); `gateway/.../ToolBroker.kt:51-55` (per-identity cap `16` and `4` and journal size `64` hard-coded; separate queue); `gateway/.../ToolBroker.kt:106` (master-first pick duplicates the scheduler rule); `JobEngine.submit`, `ImageEngine.submit` (`:34`) and `ConversationEngine.submit` (`:35`) each apply their own checks before the scheduler (`verify` which checks duplicate `PriorityScheduler` limits). `ProjectTransfers.admit` (`:79`) is a naming helper, not queue admission; it is not part of this cluster.
- Proposed home: one `Admission` policy in `core` (limits from `QueuePolicy`, master-first ordering in one function) used by `PriorityScheduler`, `ToolBroker`, and the engines.
- Risk: H (queue behaviour is contract; master priority is absolute per project instructions). Tests: `QueueChecks`, `ToolBrokerChecks`, `AdmissionChecks`, `PriorityScheduler` checks.

### D-10 Approval expiry, two rules
- Copies: `core/.../ToolPolicy.kt:55-59` (`approval.expiresAt > now` and version match) and `gateway/.../ToolBroker.kt:99-100` through `ToolApprovalWindow.expired(run, clock(), window)`.
- Proposed home: `Approval.isLive(now, policyVersion, request)` in `core`. `verify` both rules compare the same instant.
- Risk: M. Tests: `ApprovalOutcomeChecks`, `ApprovalUndoChecks`, `ToolApprovalWindow` checks.

### D-11 Test helpers copied across 48 test files
- Copies: temp-directory helpers `gateway/src/test/.../UserPurgeChecks.kt:9`, `UserPurgeResumeChecks.kt:7`, `ClientIdentityChecks.kt:8`, plus `Files.createTempDirectory(...)` calls in 48 test files; SHA-256 test helpers `core/src/test/.../ToolTemplateChecks.kt:86` and `gateway/src/test/.../ProjectZipFixture.kt:43` (`sha256Hex`).
- Proposed home: `test-fixtures/` (shared) `TempDirs.create(prefix)` and reuse `Sha256.hex` from D-03.
- Risk: L. Tests: the affected check files.

### D-12 Family delete logic, two implementations
- Copies: live route `gateway/.../ChatBranchRoutes.kt:23-25` (`storage.family`, `runs.removeChat`) and `gateway/.../UserWorkspace.kt:143` `deleteFamily` (see T-08).
- Proposed home: a single `deleteFamily` in the route service that also cleans runs, used by the route and checks.
- Risk: M-H (data deletion). Tests: `ChatBranchChecks`, `ChatTitleChecks`, `WorkspaceReferenceSafetyChecks` (`"delete-family"` scenario), `UserPurgeChecks`.

## 7. Tests and checks that exist only for dead or superseded code

- `core/src/test/.../QueueChecks.kt:56-58` (`legacyEndpoint`, T-03).
- `core/src/test/.../LoadMarkerChecks.kt:28-33` (`noteInterruption`, T-04), and `test-fixtures/android-model-storage-host/RememberedWakeChecks.kt:34`.
- `core/src/test/.../PresetChecks.kt:20-21` (`withSpeedTopK`, T-05).
- `core/src/test/.../CpuTopologyChecks.kt:51-52` (`exceedsPerformanceCores`, T-06).
- `gateway/src/test/.../ImageEngineChecks.kt:46` (`trackedWorkCount`, T-07).
- `core/src/test/.../KvAutoChecks.kt` (whole file, T-02): keep until the feature decision.
- `core/src/test/.../TurnComplexityChecks.kt` and `gateway/src/test/.../ApiEnglishChecks.kt` (only the `RequestLexicon` assertions, T-01).
- `gateway/src/test/.../ChatBranchChecks.kt:43`, `ChatTitleChecks.kt:44` (`deleteFamily`, T-08).
- `gateway/src/test/.../ProjectArchiveRejectChecks.kt:11` (W-01): the always-true check does not test what its name says; rewrite, do not delete.
- `tools/kotlin-checks.txt`: 394 entries, all resolve to an existing `*Checks.kt` file name; 0 duplicate lines. The six entries also listed in `tools/kotlin-checks-serial.txt` are intentional (the runner filters them out of the parallel list). The resolver matched file names only, not main-class existence. `verify` after removing any file: the matching line must be removed from both lists.

## 8. The 15 safest deletions (ordered by risk, lowest first)

| # | Item | Risk | Evidence | Tests to rerun |
|---|---|---|---|---|
| 1 | `McpClient.kt:5` unused `JsonParser` import (F-02) | L | 0 references in file | compile, MCP checks |
| 2 | `ImageEngine.kt:87` `trackedWorkCount` and `ImageEngineChecks.kt:46` (T-07) | L | test hook only | `ImageEngineChecks` |
| 3 | `ThreadPlanning.exceedsPerformanceCores` and `CpuTopologyChecks.kt:51-52` (T-06) | L | test only | `CpuTopologyChecks` |
| 4 | `PriorityLevel.legacyEndpoint` and `QueueChecks.kt:56-58` (T-03) | L | test only; `verify` raw-endpoint repair first | `QueueChecks` |
| 5 | `SamplingSettings.withSpeedTopK` and `PresetChecks.kt:20-21` (T-05) | L-M | test only | `PresetChecks`, settings checks |
| 6 | Deprecated `URL(String)` in host tests: `DownloadChecks.kt:10,25`, `DownloadRetryFixtures.kt:44`, `HeaderChecks.kt:31` (W-02..W-05) | L | compiler warning | host download checks |
| 7 | Rewrite always-true check `ProjectArchiveRejectChecks.kt:11` (W-01) | L | compiler warning | `ProjectArchiveRejectChecks` |
| 8 | `JobAdmin.kt:25` trailing `null` and `@Suppress` (F-03) | L | unreachable code; restructure | `JobAdmin`, queue wait checks |
| 9 | `LoadMarker.noteInterruption` and its checks (T-04) | M | superseded by `takeInterrupted` | `LoadMarkerChecks`, `RememberedWakeChecks` fixture |
| 10 | `McpConnection.readResource`/`getPrompt` and `McpClient` overrides (F-01) | M | no caller anywhere | MCP checks, `MissingToolsChecks` |
| 11 | `core/RequestLexicon.kt` (T-01) and two check references | M | test only; `verify` product rule | `TurnComplexityChecks`, `ApiEnglishChecks` |
| 12 | `/api/admin/sandbox-languages` route, `SandboxAdminRoutes.kt` (E-01) | M | no caller in web, android, tools, docs | `sandbox_languages_checks.mjs`, admin checks |
| 13 | `UserWorkspace.deleteFamily` (T-08) and the two check calls | M-H | parallel path; keep the route version | `ChatBranchChecks`, `ChatTitleChecks` |
| 14 | `KvAuto.kt` and `KvAutoChecks.kt` (T-02) | H | feature decision; docs reference it | `KvAutoChecks` |
| 15 | No 15th item meets the evidence bar; the nine legacy items in section 5 are explicitly not deletions. | - | - | - |

Items 1-8 are the safe set (no runtime path touched). Items 9-14 need the stated test rewrites in the same change.

## 9. The 10 most valuable de-duplications

1. D-01 Atomic write: one durable writer in `core/AtomicWrite.kt`, delete `host/AtomicFiles.kt` and the two private wrappers. Removes the only non-fsync write path.
2. D-02 Owner directory name: one `OwnerKey.directoryName`, seven callers. Largest correctness risk (on-disk paths), so ship with a golden test.
3. D-03 SHA-256 hex: one `Sha256` helper, about 25 copies. Mechanical, high payoff.
4. D-09 Admission policy: one configured `Admission` used by `PriorityScheduler`, `ToolBroker`, and the engines. Replaces hard-coded `16/4/64` in `ToolBroker.kt:51-55`. Highest risk; requires queue checks rerun on device-independent tests.
5. D-07 + D-08 JSON intake: one body limit constant (`JsonInput.DEFAULT_MAXIMUM_BYTES`) and one field-reader path (`JsonFields` over `JsonInput`, `WholeNumber` as the only numeric coercion).
6. D-06 Clocks: `core/Clocks.kt` with two defaults, 18 copies today.
7. D-12 Family delete: one implementation with run cleanup (T-08 is the parallel copy).
8. D-10 Approval expiry: one `Approval.isLive` rule shared by `ToolPolicy` and `ToolBroker`.
9. D-04 + D-05 Regex helpers: `Sha256Text.isHex`, `ModelFileNames.PATTERN`, and `Words.split` with compiled patterns (removes per-call `Regex` construction in `TimeQuestion` and `RequestLexicon`).
10. D-11 Test fixtures: shared `TempDirs.create` and the `Sha256` test helper, removing 3 private `tempDir` helpers and 2 `sha256` helpers.

## 10. Android and out-of-scope items noticed

- `android/app/src/main/java/nodellm/android/HubModelHeader.kt` reuses the core GGUF parser through `GgufByteSource`; it is not a duplicate GGUF parser. No GGUF duplication found in server modules (`core/.../GgufHeaderInput.kt` and `GgufMetadata.kt` are the single parser).
- `android/.../DownloadTransfer.kt:75` always-false condition and `HubHttp.kt:10,22` deprecated URL constructors (compiler warnings).
- Android `SandboxLanguageSettings` stores switches locally; the server admin route E-01 is unused by the phone.

## 11. Validation performed and what was not

Performed (read-only): private compile to `build/cleanup-audit-a/host.jar` (exit 0, 8 warnings, see section 2). Scripts above ran on the working tree as it was at audit time; other agents were editing the tree concurrently, so counts may drift by a few lines.

Not performed: no test execution (no deletion was made, so no rerun is required by this audit); no ADB or device work; no check of `src/` native code; no analysis of reflection or Gson field binding; no per-parameter default-value analysis (always-true/false default flags were not enumerated beyond the compiler warnings).

Before deleting any item, rerun the affected check classes listed above through `tools/kotlin-checks.txt` (the runner is `tools/kotlin-checks-run.sh`, which `tools/check.sh` sources) and update `tools/kotlin-checks.txt` for any file removed.

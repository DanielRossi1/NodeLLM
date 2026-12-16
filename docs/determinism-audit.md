# Determinism audit (read-only)

Status: audit only. No source, test or build file was modified and nothing was compiled or run on the
phone (no ADB). Evidence is static: `grep` over `gateway/`, `core/`, `host/`, `android/app/src/main`,
`web/*.js`, plus targeted reads of the cited lines. Claims marked "not verified" were not traced
end to end. `vault/` was not used as evidence (it is a diary and is not guaranteed correct).

## 1. Definition

"Deterministic" is used here in this precise sense. For a fixed set of inputs, the node must produce:

1. Identical control flow: the same branch is taken, and the same job is admitted next, for the same
   ordered sequence of requests, persisted state and clock readings.
2. Identical state transitions, in the same order, for the same ordered sequence of events.
3. Identical persisted bytes for every file the node writes (history, manifests, journals, attachments
   metadata, skill and preset files, exports).
4. Identical API response bodies, except fields that are explicitly timestamps or measurements
   (`createdAt`, `elapsedMs`, `exportedAt`, progress durations). These are allowed only when they come
   from the injected clock.

The inputs are: the request sequence, the persisted state, the injected clock trace, the injected random
source, the configured thread count, and the process locale, time zone and default charset. The output
must not depend on the last three unless they are configuration. "Pinned" means fixed by the code, not
by the environment.

Randomness is allowed only where it is a feature, and it must be explicit and recorded:

- User-visible sampling seeds, including seed -1 (a random seed that is resolved once and stored with the
  result).
- Identities for new records (UUID v4). The identity must be persisted and never derived from timing.
- Key and secret material (SecureRandom), and anti-injection nonces (UntrustedBlock).

Concurrency rule: any interleaving of worker threads must either be serialised by a lock with a defined
order, or be resolved by a logical sequence number. Outcomes must not depend on which of two async
completions arrives first, unless the UI explicitly shows that order.

Explicitly out of scope of the definition (see section 6): LLM token sampling, GPU and CPU numerics,
and user code run in the sandbox that reads the clock or RNG.

## 2. Scope and method

Searches: randomness (Random, SecureRandom, UUID, Math.random, randomUUID); clocks (currentTimeMillis,
nanoTime, Instant.now, ZonedDateTime.now, Date); listings (listFiles, Files.list); locale and charset
(format, toLowerCase, getBytes); threads (Thread, Executors, Timer, @Volatile, ConcurrentHashMap,
synchronized, sleep); `web/*.js` (setTimeout, Date.now, Object.keys, toLocale); state enums; test fixtures
(ports, fixed paths); `tools/kotlin-checks-run.sh` and `tools/kotlin-checks-serial.txt`.

Not covered: default-charset APIs (`String(bytes)`, `InputStreamReader`, `FileReader`) were not searched
(`toByteArray()` is UTF-8 in Kotlin, so it is not a finding); HashMap iteration in output builders and the
`web/*.js` set were sampled, not exhaustive; LLM sampling seed plumbing was not traced end to end (only
`web/model-preset.js:73`). Nothing was compiled or executed: "verified" means verified by reading.

## 3. Classification of nondeterministic sources (evidence)

### 3.1 Random and UUID (all main-code sites)

Intended and explicit:

- `core/KeyRegistry.kt:21,72-73`: SecureRandom for 32-byte keys and UUID key ids. Correct.
- `android/.../TlsIdentity.kt:50,74`: SecureRandom serial and TLS context. Correct.
- `gateway/UntrustedBlock.kt:11-13`: SecureRandom marker token. Correct (security).
- `gateway/ImageGeneration.kt:27`: `resolvedSeed`: seed -1 resolved to `random() and Long.MAX_VALUE`. The
  resolved seed is stored in the job view (`gateway/ImageEngine.kt:39,60-63`). Correct feature, but see F13.
- `web/admission.js:3,29`: `crypto.randomUUID()` as an idempotency request id, kept on the session.
- Record identities (`UUID.randomUUID()`): `gateway/ToolRun.kt:15`, `gateway/ConversationRun.kt:26`,
  `gateway/PagedChatArchive.kt:25,68`, `gateway/ProjectFiles.kt:57,107`, `gateway/ProjectRetention.kt:14`,
  `gateway/ProjectTransfers.kt:83`, `gateway/KnowledgeBase.kt:38`, `gateway/McpServers.kt:36`,
  `gateway/ChatBranches.kt:45`, `gateway/UserWorkspace.kt:100`, `gateway/AttachmentStore.kt:61`,
  `gateway/HistoryJournal.kt:16`, `gateway/CaptureFolder.kt:18`, `core/SkillLibrary.kt:40`,
  `android/.../FileExporter.kt:52`. Intended. Each identity is persisted, so replay compares stored ids.
- Import remapping: `gateway/HistoryImport.kt:19-21,27` assigns fresh UUIDs to every imported chat and
  project. Importing the same file twice gives different ids and duplicates. Intended, but not
  idempotent (F18).

Accidental (identity created during parsing, so identical model output yields different persisted bytes):

- `gateway/MiniCpmXmlCall.kt:68`, `gateway/HermesJsonToolParser.kt:80`, `gateway/QwenCallBlock.kt:32`,
  `gateway/QuestionPresentation.kt:41`: `ToolCall(UUID.randomUUID()...)`. Re-parsing the same text gives new
  ids, and the ids go into the conversation record (F01).

Tests: seeded and deterministic. `gateway/src/test/.../ChatSearchExcerptChecks.kt:9` (`Random(39)`),
`MarkupLinearChecks.kt:19` (`Random(20261122)`), `QwenParserLinearChecks.kt:22` (`Random(7)`),
`AttachmentChunkScaleChecks.kt:22` (`Random(38)`), `DocumentArchiveChecks.kt:21` (`Random(7)`). Other
tests generate fresh UUIDs for fixtures, which is harmless unless a test compares output containing them.

Retry jitter: none found. No `Random` call sits in a retry path (`android/.../DownloadRetry.kt` is
deterministic by enum).

### 3.2 Wall clock

Already injected (good pattern, with a default lambda and a test override):

- `core/PriorityScheduler.kt:13` (monotonic ms), `gateway/JobEngine.kt:12`, `gateway/AdmissionReceipts.kt:14`,
  `gateway/AttachmentStore.kt:17-19` (wall label plus monotonic ticks), `core/ParkedModelWake.kt:19`,
  `gateway/AutoTuner.kt:20`, `gateway/TuningRunner.kt:11` (with `pause` injected), `gateway/BrowserSessions.kt:8`,
  `gateway/ToolBroker.kt:9`, `gateway/SkillRoutes.kt:13`, `gateway/ModelSkills.kt:103`,
  `gateway/ProjectTransfers.kt:16`, `gateway/HistoryTransfers.kt:13`, `gateway/CaptureFolder.kt`,
  `core/CpuTopologyProvider.kt:8`, `gateway/ServerCaches.kt:4`, `gateway/RequestRateLimiter.kt:48`.

Direct reads inside logic or persisted records (not injected):

- `gateway/ConversationRun.kt:27,29,129`: `createdAt`, `nodeClock = ZonedDateTime.now()` (a default in the
  constructor, fixed per run, and used in every prompt step, `ConversationParameters.kt:46`), event
  `createdAt`. A test cannot pin the prompt date without changing the constructor (F04).
- `gateway/ChatBranches.kt:39`, `gateway/HistoryExport.kt:16` (`exportedAt`), `gateway/HistoryImport.kt:35`,
  `gateway/PagedChatArchive.kt:28` (`updatedAt`), `core/ModelRegistry.kt:80`, `core/SkillLibrary.kt:40`,
  `gateway/KnowledgeBase.kt:38`, `gateway/AttachmentModel.kt:12`: persisted timestamps from
  `System.currentTimeMillis()`.
- `gateway/UserWorkspace.kt:47`: `maxOf(System.currentTimeMillis(), previous + 1)`. The per-user monotonic
  timestamp depends on wall-clock jumps.
- `gateway/ToolBroker.kt:31-32,36`: two `clock()` reads in the same decision (ToolRun creation and
  `policy.decide(now = clock())`). If the clock moves between the reads, the run and its decision disagree (F05).
- Mixed time bases: `gateway/TuningRunner.kt:11` uses `currentTimeMillis`, `gateway/AutoTuner.kt:20` uses
  `nanoTime / 1e6`, and `gateway/ConversationRun.kt:31` uses raw `nanoTime` (F05).
- Timeouts that are logic, not injected: `gateway/ConversationRun.kt:31,35-36`,
  `gateway/ConversationDriver.kt:125,140`, `gateway/ConversationModelWait.kt:36,41,47`,
  `gateway/CompletionStream.kt:21,68,73` (idle close), `gateway/PublicHttps.kt:22-36`,
  `gateway/McpClient.kt:100,133,147`, `gateway/UserPurge.kt:62-68`, `gateway/ConversationGuards.kt:44`.
- `gateway/ImageRoutes.kt:67-80`: deadline with `currentTimeMillis`, `Thread.sleep(200)`, and a response field
  `created` from the wall clock (F11).
- `core/PriorityScheduler.kt:45,57,117`: aging uses the injected clock, so admission order depends on elapsed
  time, not only on submission order (F10).

Web: `web/chat.js:19` stamps every message with `Date.now()` and persists it (intended display time, but it
is persisted input). `web/model-context.js:48-49` and `web/user-question.js:49` use `Date.now()` for cache
and backoff decisions in UI logic. These are timing-dependent but do not write persisted bytes.

### 3.3 Iteration order and filesystem order

Deterministic (ordered maps and sets): `core/PriorityScheduler.kt` uses `linkedMapOf` and `linkedSetOf`;
`gateway/JobEngine.kt:17` uses `linkedMapOf`; `gateway/ImageEngine.kt` `describe` builds a `mutableMapOf`
(LinkedHashMap) in insertion order; `gateway/SamplingJson.kt:10` uses `LinkedHashMap`. `ConcurrentHashMap`
uses (`gateway/AttachmentStore.kt:27`, `core/ModelDescriptorRefresh.kt:12,14`, `gateway/OwnerWorkspaceLocks.kt:7`,
`android/.../ProjectorPair.kt:26`) are used for keyed lookup, not for output order.

Filesystem order reaching output or persisted state:

- `gateway/AttachmentStore.kt:49-50`: `listFiles()` then `sortedByDescending { createdAt }`. Two attachments
  with the same `createdAt` (same millisecond) are listed in directory order (F02).
- `gateway/ConversationManifest.kt:57-58`: legacy journal ids come from `listFiles()` without sorting, then
  the ids are kept as the manifest's id list (F03).
- `gateway/UserWorkspace.kt:37,82-84`: `listFiles()` then `distinct()`, with no sort in the function. The
  final order is decided by `WorkspaceListing.scan` (not verified) (F17).
- `gateway/ConversationStore.kt:33-35`: directory order for orphan and retention sweeps. Order affects only
  what is removed, not output (low risk).
- `core/ModelRegistry.kt:113-114` sorts by name (good). `core/ModelRegistry.kt:58` (`*.deleting` sweep) has no
  output order.
- `android/.../PrefixSignatureFiles.kt:21`: `sortedByDescending { lastModified() }` (ties in directory order,
  and mtime-dependent, see F08).

### 3.4 Locale, time zone and charset

- Kotlin `toLowerCase()` / `toUpperCase()` without `Locale.ROOT`: none found in `gateway`, `core`, `host`,
  `android/app/src/main` (the grep hits were only in JS strings). Kotlin `lowercase()` is locale-independent.
- `core/NowContext.kt:17`: `"The node's local time is %02d:%02d (%s)...".format(hour, minute, zone)`. Uses the
  default locale. This string goes into the model prompt (`NowContext.kt:13-15` uses `Locale.ENGLISH` for the
  weekday, but the time line does not). A default locale with localised digits would change the prompt bytes
  and the prefix cache hit (F09).
- `android/.../GpuDevice.kt:94`, `core/GpuSelfTest.kt:35`: `"%.1f".format(...)` in default locale. A comma decimal
  separator changes user-visible result text. Not persisted, but visible in logs and API messages (F09).
- Hex formatting with `"%02x"` (about 25 sites) is ASCII in every locale, so it is not a finding.
- Web: `toLocale*('en')` is explicit in most places (`web/admin-keys.js:10-11`, `web/message-time.js:7-8`,
  `web/activity-data.js:24`). `web/file-tree.js:2` uses `localeCompare('en')`, deterministic for a fixed ICU.
- Time zone: `core/NowContext.kt:15` prints `now.zone`, so the prompt depends on the node time zone by design
  (documented). Persisted data is UTC epoch ms.

### 3.5 Threads, executors, races

Good: `core/PriorityScheduler` methods are `@Synchronized`. `gateway/JobEngine.kt:131-134` `expire()` holds the
engine lock and calls the scheduler (lock order: engine, then scheduler, as in `cancel` and `submit`).
`core/ModelSwap.kt:14-24` is explicit and sequential (plan, release, load, restore on failure). `web/chat.js`
checks `captured === version` before every late write (`:23,35-36,119,130,137-147`), and the `setTimeout` loops in
`web/admin-state.js:106-113` and `web/models-page.js:107` re-check an `active` flag.

Problems:

- `gateway/JobEngine.kt:24-26` starts the worker thread in a property initializer before `runners` and
  `deadlines` are assigned. Same pattern at `gateway/ImageEngine.kt:30`. Visibility is not guaranteed when
  `this` escapes the constructor (F06). `android/.../NodeRuntime.kt:95` and `AndroidModelRepository.kt:17` start
  threads during construction (F06).
- `android/.../NativeBackend.kt:8-23,73` and `android/.../GpuDevice.kt:12-17`: many `@Volatile` fields written one
  by one, so a reader can mix two loads (F07). `android/.../ModelTask.kt:5-8` keeps `state` as a `String` (F07).
- `gateway/ImageEngine.kt:21-24` and `gateway/JobWork.kt:10-14`: progress and flags in volatile fields, no state
  enum or transition table (F14).
- Global mutable singletons set from outside, last writer wins: `gateway/ToolCallDiagnostics.kt:14-40`,
  `android/.../GenerationStepLog.kt:15-16`, `gateway/SandboxLanguages.kt:27-29`, `android/.../NodeRuntime.kt:113-121`.
- Sleep polling with deadlines in decision paths: `gateway/McpServer.kt:83-92`, `gateway/UserPurge.kt:62-69`,
  `gateway/ImageRoutes.kt:67-80`, `gateway/ConversationModelWait.kt:36-47`, `gateway/ConversationDriver.kt:140-141`,
  `gateway/ToolExecutionWait.kt:28`, `gateway/CompletionSession.kt:38`, `android/.../PrefixWarmup.kt:45` (F11).
- `core/ModelRegistry.kt:64-68` reads the library outside the lock and saves only if `records() === current`. Deliberate
  optimistic check; the saved result depends on interleaving (low risk).
- Executors: `gateway/ToolBroker.kt:18` (1 thread), `gateway/ConversationEngine.kt:18` (4 threads),
  `gateway/StreamWatch.kt:15-19`, `gateway/Attachments.kt:30`, `gateway/JobDeadline.kt:27-28`. Completion order
  across the 4 conversation threads is not defined; any output built from completion order is nondeterministic
  (not verified per call site).
- Not found: retry with random jitter; double-checked initialisation (in the searched files).

### 3.6 Mtime and file-system identity

- `core/ModelRegistry.kt:29`, `core/ModelDescriptorRefresh.kt:20,31`, `android/.../ProjectorPair.kt:19`: caches keyed
  by `(length, lastModified)`. A byte-identical copy with a new mtime is a miss (F08).
- `android/.../PrefixCacheSupport.kt:22`: the prefix cache file name includes `lastModified()`. The prompt cache is not
  reproducible across copies (F08).
- `gateway/CaptureFolder.kt:25,33`, `android/.../SharedFileProvider.kt:44`, `android/.../FileExporter.kt:51`: expiry
  by `lastModified()` (F08).

## 4. Ranked findings

Effort: S = under a day, M = a few days, L = a week or more. "Pin" is the test that would fail today and
pass after the fix.

| id | rank | area | file:line | kind | evidence | impact | proposed fix (effort) | pin test |
|---|---|---|---|---|---|---|---|---|
| F01 | 1 | Tool-call ids | `gateway/MiniCpmXmlCall.kt:68`, `gateway/HermesJsonToolParser.kt:80`, `gateway/QwenCallBlock.kt:32`, `gateway/QuestionPresentation.kt:41` | accidental random | `UUID.randomUUID()` per parsed call, persisted in the conversation record | same model text, different persisted bytes on each parse or replay | derive id from runId, step index and call ordinal, or pass an injected `IdSource` (S) | parse the same output twice with a fixed run id; assert ids and bytes equal |
| F02 | 2 | Attachment listing | `gateway/AttachmentStore.kt:49-50` | filesystem order | `listFiles()` then `sortedByDescending { createdAt }`, no tie-break | equal `createdAt` (ms) gives directory-order output | `thenBy { id }` (S) | two attachments with equal `createdAt`, shuffled listing; assert order |
| F03 | 3 | Legacy manifest | `gateway/ConversationManifest.kt:57-58` | filesystem order | ids from `listFiles()` kept unsorted, persisted by manifest rewrite | manifest bytes depend on directory order | sort ids before use (S) | legacy directory with files created in random order; compare manifest bytes |
| F04 | 4 | Clock injection | `gateway/ConversationRun.kt:27,29,129`; `gateway/ChatBranches.kt:39`; `gateway/HistoryExport.kt:16`; `gateway/HistoryImport.kt:35`; `gateway/PagedChatArchive.kt:28`; `core/ModelRegistry.kt:80`; `core/SkillLibrary.kt:40`; `gateway/KnowledgeBase.kt:38`; `gateway/UserWorkspace.kt:47` | clock not injected in persisted records | `System.currentTimeMillis()` / `ZonedDateTime.now()` in record builders and the run's prompt clock | persisted bytes and the prompt date cannot be pinned in tests | one `NodeClock` (wall plus monotonic) passed through constructors; default is system clock (M) | run each writer twice with a fixed clock; compare bytes |
| F05 | 5 | Time bases and double reads | `gateway/ToolBroker.kt:31-32,36`; `gateway/TuningRunner.kt:11`; `gateway/AutoTuner.kt:20`; `gateway/ConversationRun.kt:31` | mixed clocks, double read | two `clock()` calls per decision; ms and ns mixed | a decision can use two different times; expiry logic can disagree with the record | read the clock once per decision and pass the value down; one monotonic base for deadlines, wall base for labels (S) | fake clock that advances on every read; assert one read per decision |
| F06 | 6 | Thread start and init order | `gateway/JobEngine.kt:24-26`; `gateway/ImageEngine.kt:30`; `android/.../NodeRuntime.kt:95`; `android/.../AndroidModelRepository.kt:17` | unsynchronised escape | worker started in a property initializer before later fields; threads started in `init` | rare startup ordering bug, not reproducible | move `start()` to the last statement of the constructor, or start via an explicit `start()` call (S) | repeated constructor and immediate-submit stress with a fake worker |
| F07 | 7 | Torn snapshots | `android/.../NativeBackend.kt:8-23,73`; `android/.../GpuDevice.kt:12-17`; `android/.../ModelTask.kt:5-8` | unsynchronised shared state, stringly state | many `@Volatile` fields written separately; state as `String` | status readers can see a mixture of two loads | one immutable snapshot object behind one `@Volatile` reference; enum states (M) | interleaving harness: a reader thread that asserts each snapshot is self-consistent |
| F08 | 8 | Mtime identity | `android/.../PrefixCacheSupport.kt:22`; `core/ModelDescriptorRefresh.kt:20,31`; `core/ModelRegistry.kt:29`; `android/.../ProjectorPair.kt:19`; `gateway/CaptureFolder.kt:25,33`; `android/.../SharedFileProvider.kt:44` | reliance on mtime | cache key and expiry from `lastModified()` | identical bytes give different cache keys; expiry depends on the file-system clock | content digest (or size plus stored sha) as cache key; expiry from stored timestamp and injected clock (M) | copy a model file, change only mtime; assert the same key |
| F09 | 9 | Locale in prompt and results | `core/NowContext.kt:17`; `android/.../GpuDevice.kt:94`; `core/GpuSelfTest.kt:35` | default locale | `"%02d"` and `"%.1f"` without `Locale.ROOT` | prompt bytes (prefix cache) and result text change with locale | `Locale.ROOT` for machine text; localisation only in the UI (S) | run the check under `ar-EG`, `it-IT`, `de-DE`; assert identical text |
| F10 | 10 | Aging by clock | `core/PriorityScheduler.kt:57,117` | intended timing dependence | `score()` adds elapsed-time aging from the injected clock | same request sequence, different timing, different admission order | keep aging, but define it in logical ticks (the sequence number) or record the clock trace (M) | fixed clock trace replay; a second run with a skewed clock must give the same admission order when aging is logical |
| F11 | 11 | Sleep polling in decisions | `gateway/ImageRoutes.kt:67-80`; `gateway/McpServer.kt:83-92`; `gateway/UserPurge.kt:62-69`; `gateway/ConversationModelWait.kt:36-47`; `gateway/ConversationDriver.kt:140-141`; `gateway/ToolExecutionWait.kt:28`; `gateway/CompletionSession.kt:38`; `android/.../PrefixWarmup.kt:45` | timing-dependent control flow | `Thread.sleep` loops against `currentTimeMillis` or `nanoTime` | outcome depends on quantum and scheduling; untestable without real time | a `Waiter` with an injected clock and a `Condition` with timeout; no sleep in logic (M) | clock-skew harness; assert the same terminal state |
| F12 | 12 | Test runner and sleeps | `tools/kotlin-checks-run.sh` (`_kotlin_check_one`: `-Djava.io.tmpdir=$TMPDIR`); `gateway/src/test/.../RetentionRestartChecks.kt:22`; `gateway/src/test/.../ConversationEventCapChecks.kt:27`; `host/src/test/.../DownloadNetworkChecks.kt:16-17`; `host/src/test/.../DownloadAutoResumeChecks.kt:26-27`; `tools/kotlin-checks-serial.txt` | parallel runner plus wall-clock tests | 64 `Thread.sleep`/`delay` sites in tests; 6 checks are serial only; shared `build/tmp` as temp root | flaky checks under load; shared temp root under parallel runs | per-JVM temp dir (`mktemp` per check); fake clock for the host download checks; move the 6 serial checks to a fake clock (S to M) | run the list with `KOTLIN_CHECK_JOBS=1` and with N jobs; the exit codes and per-check results must match |
| F13 | 13 | Image seed source | `gateway/ImageEngine.kt:16`; `gateway/ImageGeneration.kt:27` | feature, weak source | default `randomSeed = System.nanoTime()` | two submits in the same tick get the same seed; a low-entropy source | inject a `RandomSource`; use `SecureRandom` or `SplittableRandom` for seed -1 (S) | injected source; seed recorded equals the resolved seed; same seed gives the same bytes on the stub backend |
| F14 | 14 | Image job lifecycle | `gateway/ImageEngine.kt:21-24,39-46`; `gateway/JobWork.kt:10-14` | implicit state machine | progress and flags spread across volatile fields; work record removed by `scheduler.retains` | no single transition table; a describe after removal returns null | one enum state and a transition table, owned by the engine (M) | exhaustive (state, event) test |
| F15 | 15 | Job state transitions | `core/PriorityScheduler.kt:70-75` (finish), `:80-86` (cancel), `:93-96` (expire) | implicit transitions | `finish` keeps CANCELLED silently; `expire` sets INTERRUPTED without checking that the job holds a slot; cancel leaves the slot until the worker exits | illegal transitions are no-ops, not errors; outcome depends on order of cancel and finish | explicit `JobState` transition table; reject or name every no-op (S to M) | test all pairs of (state, event); assert accept or reject |
| F16 | 16 | Web image send race | `web/image-chat.js:97-106` (POST, then save job id only if the chat token matches), `:78` (cancel only on a falsy follow result) | async interleaving | job id saved after `await` POST; if the chat changes during POST, the id is not saved and nothing cancels the job (read by reading; not exercised) | a job can run with no record, depending on timing | save the job id before any chat-visible change, or cancel in the stale branch; keep the `version` pattern used in `web/chat.js` (S) | Node harness with controlled promise resolution order; assert the job is either tracked or cancelled |
| F17 | 17 | Workspace listing order | `gateway/UserWorkspace.kt:37,82-84` | filesystem order | `listFiles()` then `distinct()`; order decided downstream (not verified) | listing order can depend on directory order if the downstream sort is not total | sort at source; make `WorkspaceListing.scan` order total (S) | shuffled listing wrapper; compare listing JSON |
| F18 | 18 | Import idempotency | `gateway/HistoryImport.kt:19-21,27` | intended, not idempotent | fresh UUID for every imported record | importing twice duplicates chats | document as intended, or derive ids from the source id plus import id (S) | import the same file twice; assert the documented result |

Lower-ranked notes: `gateway/ConversationStore.kt:33-35` sweep order (no output effect); `web/chat.js:19`
persisted `Date.now()` (intended display time, must become an injected input); `core/NowContext.kt:15` time zone
in the prompt (intended, documented).

Good patterns to keep: `core/PriorityScheduler` total order (`compareBy score, then -sequence`,
`:57-61`); `core/ModelSwap` explicit sequence; `web/chat.js` version tokens; `active`-flag `setTimeout` loops;
seeded `Random` in tests; `tools/kotlin-checks-run.sh` keeps log order and the first failing exit code.

Intended randomness (keep, see section 3.1): key material, anti-injection nonces, record ids, seed -1 (resolved
value stored), admission request ids. Intended wall-clock labels (`createdAt`, `exportedAt`) must come from an
injected clock so tests can pin them.

## 5. Tests to add (determinism harness)

Harness idea: run the same scenario N times (N = 20) with (a) a fake clock in several skew profiles (monotonic,
jump back, jump forward one day, one read per tick versus many); (b) shuffled `listFiles` order through an
injected lister; (c) a controlled executor with seeded task delays (no real sleeps); (d) locale and time-zone
variants (`-Duser.language`, `-Duser.timezone`, `-Dfile.encoding`); (e) worker-pool sizes. Compare raw bytes of
every persisted file, every API response body and the ordered transition trace. On a difference, report the first
differing byte offset and transition; any difference fails the check.

Concrete checks (ordered by value):

1. Byte replay of each persistence writer (history export, attachments, manifest and journal, skills, presets,
   project files) with a fixed clock and id source; run twice, compare bytes (F01, F04).
2. Shuffled listing through the injected lister for `AttachmentStore`, `ConversationManifest`, `UserWorkspace` (F02, F03, F17).
3. Locale matrix (`ar-EG`, `it-IT`, `de-DE`, `tr-TR`) for `NowContext.turnNote` and `GpuDevice` result text (F09).
4. Clock skew on `JobEngine`, `ToolBroker`, `ConversationRun`: admission order, terminal states and error strings identical across profiles (F05, F10, F11).
5. Exhaustive (state, event) test for `JobState` and image states: accept or reject, never a silent no-op (F14, F15).
6. Constructor and thread-start stress for `JobEngine` and `ImageEngine` (F06).
7. Torn-snapshot reader for `NativeBackend` and `GpuDevice` snapshots (F07); host-runnable only after extraction.
8. Mtime independence: copy a model file with a new mtime, assert the same cache key (F08).
9. Image seed reproducibility on the stub backend; seed -1 stores the resolved seed (F13).
10. Node race harness (`.tools/node/bin/node`) for `web/chat.js` and `web/image-chat.js`: reversed promise resolution, job tracked or cancelled (F16).
11. Parallel runner equivalence: `tools/kotlin-checks-run.sh` with `KOTLIN_CHECK_JOBS=1` and default, same per-check exit codes (F12).
12. Fixed-name guard: each `File("build/...")` literal used by one test file only (true today, except the shared `build/tmp` parent, F12).

Existing checks to keep: `gateway/AdmissionChecks.kt`, `core/QueueChecks.kt`, `core/ModelOrphanChecks.kt`, `gateway/ChatBranchChecks.kt`.

## 6. What cannot be made deterministic (documented limits, not bugs)

- LLM token sampling with temperature above zero, unless a seed is fixed and the whole computation is
  reproducible. Even with a fixed seed, output can change with: the thread count (reduction order in ggml
  kernels); the CPU variant and its SIMD path (NEON, dotprod, i8mm); GPU versus CPU numerics (different
  accumulation order and precision); the batch shape. Batch shape changes with arrival timing under continuous
  batching and parallel slots (`docs/continuous-batching.md`), which can change floating-point reduction order.
  This is expected behaviour of the numerics, not a scheduling bug. It must be stated as a limit and measured,
  not assumed. Not verified in this audit for this codebase (no run was made).
- Speculative decoding and image diffusion: the same numeric limits apply; speculative acceptance changes
  timing and step counts, not the greedy text (to verify). Not measured here.
- Wall-clock values, durations, battery, temperature, RAM and CPU readings: environmental inputs, excluded
  from byte comparisons unless injected.
- Network content (Hugging Face, search, MCP, the public web): changes over time, cannot be pinned.
- Sandbox user code: Lua exposes `os.time`, `os.clock`, `os.date` (`gateway/SandboxLanguages.kt:20`). Lua 5.4
  `math.random` is seeded at state creation (to verify on the bundled version). A fixed sandbox seed is a
  product choice.
- Device GPU availability and fallback: decided by each device's self-test, so two phones can legitimately differ.

## 7. Recommended order and status

1. F02, F03, F09, F13 (S, pure logic, easy to pin).
2. F01, F04, F05 (S to M, need clock and id injection).
3. F06, F07, F15 (S to M, concurrency and state shape).
4. F11, F12 (M, harness and sleep removal).
5. F08, F10, F14, F16, F17, F18 (M, design choices and cache keys).

Status: read-only audit. Not compiled, no host test run, no phone check (no ADB). Evidence is static grep and
targeted reads with the line numbers above. F10 and F18 need a product decision.

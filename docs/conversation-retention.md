# Transactional conversation journal retention

The operational conversation journal keeps at most100 selected snapshots per owner,
512KiB each. The previously reproduced failure remains recorded unchanged in
`build/job-shutdown/retention-failure.json`: eviction before a failed save lost an
original record. The new admission persists a manifest intent and the candidate
snapshot before atomically replacing the selected-ID manifest. Only then can it
remove the oldest eligible terminal snapshot. Outstanding workers are protected.
ConversationEngine dispatches no worker before this durable admission succeeds.

`retention.index` contains IDs only: selected IDs plus one pending candidate or one
retired ID. An uncommitted candidate stays invisible; recovery removes only that
transaction-owned candidate. Committed recovery keeps the new snapshot and cleans
the retired file. It never restores old snapshot bytes over a newer write. Cleanup
failure keeps its marker, preserves readable selected snapshots and existing-record
updates, and blocks new admissions until cleanup succeeds. Physical snapshots are
bounded to100 selected plus at most one transaction candidate/retired snapshot.
Partial writes also have fixed transaction-owned names. Unexpected directories are
refused rather than recursively deleted. Unknown files are never swept for cleanup.

Existing UUID snapshots are discovered without modification until the first
admission writes an index. Unsupported/corrupt manifests, missing selected snapshots
or excess legacy records fail closed. Once an index exists, directory scanning
cannot accidentally re-admit retired or uncommitted files. `save` now updates only
selected IDs; the internal initial-write call is `admit(user,id,data,activeIds)`.
History-off retains its RAM-only path. Ownership and API request fields are unchanged.
Nonterminal stored snapshots read as INTERRUPTED; no model, tool, approval or job
is resumed. This remains a finite operational journal, separate from chat history.

Host evidence: real failed rename preserves all100 originals;9 admission I/O faults,
8 recovery I/O faults,3 simulated crash boundaries and3 actual isolated JVM abrupt
exits/reopens. Recovery preserves independent newer writes. Deferred cleanup is
bounded; an error before commit dispatches zero model/tool work. Orchestration,
consent/history-off, master lane and HTTP regressions pass. Fixtures use UUID paths
and were removed. Existing unrelated suites were not repeated in this phase.

Build64s, lint0errors8existing warnings, signatures/16KiB/166web+8skill/no weights,
14 native libraries matching bd8ba566. Historical candidate `9fc773591d5e19c12ea3f6abb0896042eaffaa488f17d58d698375fc6d3b9233` is archived in
`build/conversation-retention/apk/`; `validation.json` scopes PASS to host/build.
`final.json` leaves specific target validation pending; a subsequent general
build/install/smoke report is a separate evidence scope.
That general smoke is not a specific retention/shutdown/background target proof.

Sources have subsequently changed for P19. Do not capture today's source tree as
the old candidate's baseline or install the historical APK as the current build.
Use the coordinated combined build. No power-loss durability, directory-fsync,
Android process-death generation recovery or semantic equivalence is claimed.

## Specific Android proof18October2026

`build/conversation-retention/target/validation.json` now passes on installed
V15 `bf0d0dc1b6f4560c4a34c1140170d2306ec6aba5188e9bcacc299ed8e6d7e2dc`.
The main APK is unchanged; only a dedicated test APK was built. Artificial
100-record journals live in a UUID app-cache directory, separate from personal
journals. Actual Android file operations pass9 admission I/O faults,8 recovery
faults,3 simulated commit boundaries, an actual rename failure, bounded101-file
deferred cleanup, active-ID protection, owner isolation, rejection of late
resurrection and preservation of newer independent bytes.

Two preregistered instrumentation stages use different actual Android process
IDs. A generated WAITING_APPROVAL snapshot reopens as INTERRUPTED with100
selected records; newer writes survive the next admission. This proves journal
read/reopen over process turnover, not recovery of a running generation, tools
or approvals. No inference/job/tool was submitted or replayed. It is not an
OS power-loss, directory-fsync or arbitrary-crash matrix.

The UUID cache was removed, the existing Smoke test runner restored and current
profile/chat/active model compared. Fresh final backup212files and original-file
comparison pass:210byte-identical, only expected WebView serialization/date
metadata differ. Model-library bytes, all four models and saved presets remain.
The original100→99 failure and earlier host/build reports are preserved.

## Chat deletion removes its run records

Deleting a chat deletes every retained conversation run bound to it. A run is bound
when its stored record names the chat (`chat`, written by new admissions), or when a
message of the chat references the run through `runId` or `toolRunId` (runs saved
before the record named its chat). Runs of other chats, and runs of other users, are
untouched. Full account erase still removes all runs of a user.

Order and failure: the chat is refused with HTTP 409 `CHAT_RUN_ACTIVE` while one of its
replies still runs; stop the reply and delete again. Otherwise the engine lock is held,
the matching runs are purged, then the chat is deleted. The purge first commits
`purge.intent` (the run IDs), removes the snapshot files, rewrites `retention.index`
without them, and clears the intent. Any crash point leaves a state that the next read
of the journal completes; a failed intent write leaves every run unchanged. If the chat
file deletion fails after the purge, the chat remains without its runs and a retry
completes the deletion. Deleting a family of branches purges each chat in turn.

Project deletion does not purge runs. A run bound only to a project, with no chat
binding and no message reference (for example a Work run never saved to a chat), keeps
its transcript until the user is erased. Deleting the returned chat covers the runs
that the chat saved or references.

Regression: `ChatRunPurgeChecks` (refusal, bound and referenced removal, isolation
between chats and users, disk, index and list, route 409/200) and `ChatRunJournalChecks`
(failure before the intent, crash between removals, crash before clearing the intent).

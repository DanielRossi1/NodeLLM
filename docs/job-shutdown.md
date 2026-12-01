# Orderly inference-engine shutdown

`JobEngine.close()` is an explicit in-process lifecycle operation. It stops new
admissions and interrupts every still-live job under the same admission lock.
It never resubmits jobs. Queued jobs that never entered the runtime request zero
usage settlement exactly once, including callers without read/cancel scopes.
A settlement storage failure is reported for that job and does not prevent other
jobs from stopping. Failed accounting is not retried automatically; its original
reservation may remain conservatively charged.

Running jobs retain their inference slot and backend ownership until the worker
actually returns. Partial text is retained and late text is discarded. Actual
backend token counters are settled, with cancellation as the finish reason for
work interrupted by shutdown. If the runtime never supplies counters, existing
conservative unknown-usage accounting still applies. Stop is cooperative.

Already-terminal COMPLETED/FAILED/CANCELLED/INTERRUPTED results remain terminal;
shutdown does not turn completed polling into a fabricated interruption. Pending
pollers observe their retained result after the lifecycle notification. Shutdown
is distinct from a deadline: it does not set `deadlineExceeded` or pretend time
expired. Repeated successful close releases the backend once. If the worker does
not stop within the existing five-second join, close fails and leaves the backend
owned; a later close can retry after the worker has actually returned.

This is not job persistence, process-kill recovery, Android background survival or
a new shutdown endpoint. The Android foreground service currently stops its HTTPS
listener and pauses downloads on destruction; it does not call `JobEngine.close`,
because the process may still serve native chat. That behavior is unchanged. No
active phone process is killed to validate this change.

The previous source failed a controlled host reproduction in
`build/job-shutdown/reproduction.log`: a queued job remained QUEUED after close.
The regression suite additionally checks one running backend held after its
cancellation callback, zero queued executions, one settlement per lease, preserved
completed polling/partial text, discarded late text, actual counters, reduced
scopes, failed settlement isolation and idempotent backend release. No prompt,
quality, performance or numerical baseline is measured by these fixtures.

Host checks, Android build/packaging and actual installation are tracked
separately in `build/job-shutdown/`; completion status belongs in [verification](verification.md).

## Validation state

Full host/HTTP suite PASS in `check.log`, followed by recompile/focused tests that
also hold an uncooperative backend beyond the five-second join and retry close
after its actual return. Android build62s/lint0errors8existing warnings,
signatures/16KiB alignment/166web+8skill/no model weights PASS.14 native libraries
match the previously installed bd8ba566 reference. Candidate APK
`3d811444cd0586dc46c2356795358e65c4a4183baf73921c98f21aa3a0248ee0`
is **not installed**. Read-only readiness found another phone UI focused; actual
installed APK hash remains bd8ba566. No fresh profile/model backup, inference,
tool, restart or instrumentation was attempted on the phone during this phase.
`final.json` therefore keeps TARGET_PENDING; host/build PASS is scoped separately.

A separate storage failure was reproduced, not fixed by this candidate:
`ConversationStore.admit` evicts the oldest of100 snapshots before the new save.
Injecting a failed commit left99 original snapshots and no new snapshot.
`retention-failure.json` remains FAIL with the isolated UUID fixture cleaned.
This needs a retention transaction/manifest; never restore an old user snapshot
over newer data as a test workaround. The first standalone reproducer compile
failed on missing Kotlin whitespace and is retained in `retention-repro.log`;
the corrected reproducer is `retention-repro-final.log`. No target data was involved.

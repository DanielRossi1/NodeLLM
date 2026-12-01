# Asynchronous inference deadlines

`POST /api/jobs` accepts optional `timeoutMillis`, an integer from 1 to 600000.
The default and maximum are ten minutes. The server measures monotonic elapsed
time from admission, including queueing, independently of polling, browser
connections or screen visibility. This field is outside generation parameters:
files, prompts and model output cannot change it.

A dedicated engine monitor checks every 100 ms. Expiry changes a queued or running
job to `INTERRUPTED`, sets `deadlineExceeded: true` and a readable error. A queued
request never enters the runtime and its token reservation is settled with zero
usage exactly once. A running request signals cooperative cancellation, preserves
partial text, and settles actual counters when the backend returns. Late text is
discarded. Its inference slot remains occupied until the backend actually exits;
expiry does not forcibly destroy a runtime or permit concurrent model execution.
Timing is best effort, not an Android real-time guarantee. Native prompt/decode
work may delay its response to cancellation.

`GET /api/jobs/{id}` reports `timeoutMillis`, `remainingMillis` (nonnegative time
until the deadline, including for retained completed jobs) and `deadlineExceeded`.
Existing state/error fields carry expiry through native push and LAN polling.
The native queue also exposes timeout and expiry. User cancellation still requires
`jobs:cancel`; internal expiry is independent of that scope and does not grant it.
A terminal job never becomes expired later. No request is resubmitted or replayed.

All JobEngine admissions have the ten-minute bound, including internal model turns.
Completion APIs retain their shorter session timeout (normally 120 seconds), and
tool conversations retain their existing overall wall-time/step/token limits.
`timeoutMillis` on `/api/jobs` does not alter either of those API contracts.

This addresses unattended job lifetime only. Backend jobs remain in memory.
Generation recovery after process death remains open. Lost admission-ID lookup
is now implemented separately through [owner-private receipts](admission-recovery.md);
it does not repeat submissions or survive service restart.

Validation: `build/job-deadlines/final.json` PASS on APK
`ccd1be9a83e10f286532aaefaea15d2210625119ad811b54007c7ddce2c63884`.
Deterministic host clock/blocked-runtime tests prove queue refunds, preservation of
partial text, exact accounting, reduced scopes and slot retention after expiry.
Full host/HTTP checks, build59s/lint0errors8warnings, signatures/16KiB and unchanged
14 native libraries PASS. No model weights are packaged.

Actual Android17/API37/arm64 SM-A528B with MiniCPM5: native four-second deadline and
LAN queued500ms deadline, no GET for4.5seconds, terminal native push, strict bounds,
bidirectional owner404, queued zero usage and eventual engine idle PASS. Native
expiry occurred during prefill (436prompt/0completion): no visible native partial
was produced; the nonempty partial/late-output control is a host test. Starting
battery30°C/OSthermal0. This is lifecycle validation, not a speed or quality benchmark.
Profile/active model/all presets, three exact metadata hashes and63 original
workspace files matched the fresh private backup; only the UUID fixture was cleaned.
Earlier source-length and post-install PID harness failures are retained separately.

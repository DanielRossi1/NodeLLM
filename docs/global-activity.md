# Global activity and cancelled worker retention

The phone's master-only `GET /api/admin/node` includes `activity` with five
booleans: `busy`, `inference`, `conversations`, `tools`, `model`. It contains no
owner IDs, prompts, arguments, answers or tool results. LAN administration remains
403. A question awaiting input or an approval can keep the node busy while
`engineBusy` is false. Cancelled work remains busy until its scheduled callback
actually returns; terminal UI state alone does not prove physical idleness.

Tool and conversation admission limits now count these outstanding callbacks.
Their journal entries cannot be evicted while callbacks are queued or running.
This prevents repeated submit/cancel from bypassing client limits and growing
executor work without bound. Master eligibility remains outside the shared client
cap. Cancelled queued tool callbacks still execute only their cancellation check;
no cancelled tool body is replayed or newly authorized.

Model picker, load/reload, unload, active preset, engine settings and system-prompt
changes reject observed activity with409 `NODE_BUSY`. The owning import/load task
may ignore its own model-task flag internally, while respecting conversations,
tools and inference. Inactive presets and library downloads keep their existing
independent behavior. This is an observation across separate locks, **not an atomic
maintenance lease**: new work can arrive after a check. Complete service lifecycle
admission gating and generation recovery remain open.

`tools/eval/idle.py` provides the shared runner guard before install, restart or
instrumentation. It permits a stopped app or an explicitly idle aggregate. An
alive app with missing/unavailable activity fails closed; it never launches,
stops, invokes debugger methods or clears another owner's work. Device/LAN smoke
and historical restart runners now call it. Older active-kill fixture scenarios
are intentionally refused under the current user constraint. The English UI
preflight also requires an explicit `activity.busy === false`.
Both runner guards additionally read the existing download state and refuse
DOWNLOADING/VERIFYING/PAUSING/CANCELLING or a missing state. This does not add
download execution to the five-boolean activity API. Active-download states were
covered with host mocks; the target check observed the current idle download only.

## Evidence on16 October2026

Installed APK `bd8ba5666fbd613cf0359f69ad955ed97b8aec6acabca9d1b2c04075c93e4c42`,
hash read back. Product validation and preservation: `build/global-activity/final.json`.
Full host/HTTP suite PASS in `check.log`; the added WAITING_USER case and renamed
helper were then recompiled and passed in `waiting-user-check.log`. Host fixtures
cover input/approval waits, orchestrations in WAITING_USER/WAITING_APPROVAL with
inference idle, cancelled executor drain, submit/cancel quota pressure, master
eligibility, and model-task observations. They do not measure target performance.

Android SM-A528B, Android17/API37, arm64-v8a: UUID client question WAITING_INPUT
and code approval WAITING_APPROVAL both visible while engine idle. Six actual
native model operations returned409 without changing the model/preset. Client
admin403; preflight deliberately rejected the question. The shared runner guard
was separately tested idle→own question→cancel→idle, without install/stop or
instrumentation. No inference or approved tool execution was admitted. Both
fixtures were revoked/forgotten and only their owner data removed.

Build59s, lint0errors8existing warnings, signatures/16KiB alignment,166web+8skill
assets, no model weights.14 native libraries match the fresh installed1cf33401
reference exactly. Profile, selected model, all presets,3exact metadata files,
63original workspace files and the original key record match the fresh private
backup. No snapshot was restored over current data.

## Failed diagnostics retained separately

The old APK lacked the aggregate API. A one-time read-only JDWP bootstrap probe
was attempted without thread suspension, method invocation or payload reads.
**The runner queried a null executor-worker array; Android ART/JDWP aborted the
old app.** This is a failed diagnostic, not a passing lifecycle or idle test:
`legacy-probe-first.log`, `legacy-probe-second.log`, `bootstrap-crash.log`.
The probe is abandoned; do not rerun `build/global-activity/legacy-jdwp.py`.
The new APK was installed only after the process was confirmed stopped and all
original metadata/workspace hashes were rechecked. No retrospective claim that
all activity was idle before that debugger failure is made.

An initial unit-test setup also omitted its socket mock and hit the host sandbox;
`maintenance-guard-setup-failure.json` retains that failure. Corrected unit tests
mock all transport calls; the real guard was validated separately on the target.
These failures remain failures. Product PASS does not imply process-kill recovery,
power-loss durability, complete lifecycle reliability or a numerical baseline.

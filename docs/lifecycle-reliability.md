# Stop before submission and idle restart persistence

Global activity observations, cancelled worker retention and runner preflight
were subsequently added: [contract, evidence and failed bootstrap diagnostic](global-activity.md).
The current APK/status are tracked in [verification](verification.md).

If Stop is pressed while chat is still saving its correlation record, neither
JobSession nor ConversationSession may send an inference POST. The shared
admission helper now checks the captured cancellation intent before submitting.
The archived error has no job/run/receipt ID, and reopening it performs no lookup
or resend. If a POST had already started, the existing deferred cancellation path
still obtains and cancels that same request with its captured identity.

Regression reproduced before the fix in `build/lifecycle-stop/reproduction.log`.
Focused JS tests cover both session types, a paused correlation save, zero
POST/GET/DELETE before admission, inert reopen, already-started deferred cancel,
stale identity/reset, history-off, storage failure and receipt recovery.

Installed APK `1cf33401a61524f69058331340c40722b21ca001155d1be75e78afe74f6e98fb`;
`build/lifecycle-stop/final.json` PASS. Build34s/lint0errors8warnings, signatures,
16KiB alignment,166web+8skill assets, no model weights. All6DEX and14 native
libraries are byte-identical to the fresh installed5bdf0366 reference. Only the
web cancellation guard changed in production. Full host/HTTP was not repeated
for this JS-only fix; focused JS and actual target evidence are recorded separately.

Android packaged JobSession and ConversationSession rejected pre-submit Stop with
zero client calls. Firefox157.0.1 held the reply of a **real** correlation-history
save, pressed Stop, released the save, and observed no job/run or receipt lookup.
The cancelled record had no operational ID, and reload/reopen stayed inert. The
screenshot was reviewed. These tests admitted no inference or tool execution.

An **idle process restart** then verified existing master tool rules, endpoint
priorities, exact node-config bytes, HTTPS port and certificate fingerprint. The
master policy was read and compared; no policy was changed for testing. Four UUID
fixture keys exercised active/HIGH/custom output limit, suspended, revoked and
expiry lifecycle. Settings and digest-only records survived restart exactly;
correct secrets produced their expected200/401 status, wrong secrets learned only
UNAUTHORIZED, and client administration remained403 with USER role.

The one original key record remained identical. Before and after the tests,
profile, selected model, all presets,3metadata hashes and63 original workspace
files matched a fresh private backup. All five fixture keys and their own data,
credentials and Firefox profile were removed; engine idle and no approvals pending.
No old user snapshot was restored. No benchmark or numerical baseline was taken.

This proves preservation of the **current persisted policy** and key lifecycle
across an idle restart. It is not a complete policy-configuration matrix, power-loss
proof or generation resume test. Generation jobs and admission receipts remain in
memory; no generation or tool is replayed after restart. Other lifecycle/storage,
background-download and complete recovery criteria remain open in the roadmap.

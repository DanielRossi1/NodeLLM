# Work lock lifecycle and lightweight background polling

V16 changes lock ownership and background state reads. Installation and target
results are kept outside this distribution, and build/background-locks-v16/; a build alone is
not evidence of background survival or lower power use.

The policy remains unchanged: request a timed CPU lock while inference, tools,
download/verification/pause or model load/import is active; request Wi-Fi locks
while the HTTPS server exists. No model, preset, prompt, permission or generation
budget changes. Android determines the effective behavior of each lock mode.

The old update/close operations could race: shutdownNow does not join an update
already inside a platform acquisition, so that update could acquire after close
had released the handles. LockController serializes apply and close under one
monitor. Close marks the owner closed before releasing its handles; an earlier
apply completes first, and any later apply cannot acquire anything.

Each CPU/Wi-Fi handle is independent. A failed Wi-Fi acquire must not hide a
missing second handle behind an aggregate held flag. A later apply retries only
missing Wi-Fi handles; timed CPU locks are renewed while work stays active.
Failures checking held/acquiring/releasing are isolated from the other handles.
Apply returns failures to the Android adapter for logging. Close attempts every
held release, including when another release fails; it cannot guarantee that a
failing platform service actually releases its handle. A later close may retry.

WorkLocks and EventNotifier now read ModelTask and a bounded download view
without enumerating the full model library and calculating RAM assessments every
two seconds. The normal Models endpoint retains its complete view. This removes
those repeated calls from these two loops; battery, CPU and latency effects have
not been measured.

Host regressions cover policy states, timed renewal, independent retry after a
partial Wi-Fi acquisition failure, release failure isolation, an apply blocked
inside acquire while close waits, no acquisition after close, and a throwing
held getter. The platform handles are represented by controlled fakes. Master
stop/battery routes are also tested against the actual gateway with a fake
NodeControl; those checks do not stop an Android node.

The dedicated WorkLocksTargetInstrumentation passed on installed V16: its own
CPU and two Wi-Fi handles were held, released, and stayed released after
apply/update following close. It
submits no inference, job, tool, download or approval, changes no screen/keyguard
state and does not test reachability or energy use. Host guards and a fresh
verified backup precede install/instrumentation; preserve profile/chat/model
selection and restore the previous test runner afterwards.

StopOnce and foreground-restart-refusal proposals remain separate
private drafts. V16 does not change NodeShutdown or NodeService. HOME, screen-off,
Doze, LAN reachability, arbitrary crash/restart and generation recovery retain
their separate pending criteria. No new attempt of the exhausted native visual
quality proposal is authorized by these lifecycle fixtures.

V16 installed/reread SHA-256 is
`759c10eb9281b5e711ee19e655f8a4d93d1bc3351b458f73f16c6044376452db`.
Full92 Kotlin groups plus JS/native/HTTP/MCP and48 exact templates passed;
the later added throwing-held regression compiled and passed separately.
Android build/lint/signature/16KiB/assets pass,14 native libraries match V15,
754 source/test/tool files are frozen and independently archived. Fresh final
backup212files and preservation checks pass with profile/chats/library/presets
unchanged. These are lifecycle/correctness checks, not energy measurements.

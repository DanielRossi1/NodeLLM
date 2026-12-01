# Model metadata failures

Model-library and model-preset reads now distinguish corrupt persisted metadata
from invalid caller parameters. `ModelDataUnavailable` becomes503 with API code
`MODEL_STORAGE_UNAVAILABLE` only on the native master administration path.
The English message identifies library or preset data, explains that existing
files are preserved and asks for a valid backup or explicit preset replacement.
Internal paths and parser exception details are not sent to the user.

Missing library/preset files retain their existing empty/default semantics.
Existing unreadable, oversized, malformed UTF-8, JSON-null, malformed/invalid or
duplicate registry records do not silently become empty defaults. The read does
not write/delete metadata, `.partial` files, weights or presets. Explicit repair
with the original valid bytes recovers normal reads. Existing legacy optional
fields remain supported. Saved presets continue to validate generation/context
limits. New caller errors still return400; storage I/O write errors retain their
existing handling, rather than being reclassified as read corruption.

This is diagnostic protection, not automatic repair or a new backup UI. Normal
registry/preset schemas and on-disk paths remain unchanged. The fixture tests use
a separate directory and never corrupt or replace the master's actual data.
No inference/template/kernel or numerical baseline changes are involved.

## Validation

Host core and native-route contracts in `build/model-storage/check.log`: corrupt
library/preset, null/missing fields, oversize/UTF-8, duplicates, bytes/weights
preservation and explicit restoration PASS; native503, external403, invalid
input400 and unrelated authenticated session200 PASS. Existing host suite also
passes; last HTTP socket stage needs the authorized localhost run in `http.log`.
Android build/lint0errors7known warnings, signaturev2 and16KiB alignment PASS.
Candidate `9d8eff31f76eb8aa26624eeec1c3c36717ffe5406aa19eb1ee95d12b0f19d9a6`
has139 matching web assets and14 unchanged native libraries from b5bb.
It has **not been installed or tested on the phone**: resumed ADB discovery
found no single authorized target. `ModelStorageSmoke` uses isolated app-private
fixtures, never real metadata; instrumentation flag modelStorage leaves the
existing service running. Capture a fresh private profile/model/preset backup
before installation, then execute the isolated test and normal UI/LAN checks.
The old backup must not overwrite preferences changed during the interruption.

The earlier escalated HTTP/build action was not executed because the automatic
approval reviewer exhausted its quota. After its stated17:15 reset the same
authorized action was accepted and completed; this was not an unsafe-action
determination. `target-pending.json` records the remaining target limitation;
at that stage the last target-verified APK remained b5bb.

The later packaging-only candidate in `build/legal-packaging/apk/` includes
these diagnostics and the corresponding test APK, plus the missing NanoHTTPD
and nlohmann/json legal texts. Its SHA-256 is
`3f049ff0edeb828e4c64c0c6cce492efab3a5667fcfc3d3aa02e2de354a3c1fa`.
Host/HTTP/build/lint/signature/16KiB passed again. That app/test pair was then
installed when USB returned, after a fresh verified private backup. The installed
APK hash matches3f049ff0. Isolated modelStorage instrumentation PASS: native503,
test metadata/weights preserved, actual library unchanged, fixture removed and
no model selection or inference inside this diagnostic test. WebView and Firefox
LAN regressions PASS, including a real MiniCPM5 chat; profile, active model and all
presets equal the fresh backup, queue idle. Reports in `build/legal-packaging/target/`
and the current `build/legal-packaging/report.json`; older9d remains historical
build evidence, never installed. No numerical baseline was recaptured.

## Fresh context limits for presets

The installed source reads the current GGUF header before saving a preset.
A cached library descriptor cannot raise or lower a declared context limit.
Unreadable headers are refused before a preset write; existing model, registry
and preset files are preserved. Unknown declared context keeps the existing
policy rather than inventing a limit. This applies to manual and Automatic
presets; API formats and previously saved settings are unchanged.

Twenty actual-source JVM cases with explicit platform stand-ins cover stale
higher/lower limits, matching valid/invalid limits and a corrupt header through
both save entrypoints. These checks do not establish Android platform behavior
or native allocations. A separate guarded package update, normal startup and
current-interval preservation audit passed with all included state files
byte-identical and four model-library identities preserved. This is startup
and preservation evidence; Android preset-save functional execution remains
separate from the JVM checks.

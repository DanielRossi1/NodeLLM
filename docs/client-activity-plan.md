# Client activity and model memory assessment

User request15 October: model downloads must automatically show whether they
fit available device RAM; web clients need an activity view inspired by the
provided screenshot. Photos remain a separate, unverified vision requirement.

Design: keep the existing mineral/petrol/copper palette and Bricolage headings
from design.md. A single Activity entry in Profile opens a dialog: token calendar
above, measured usage and model ranking below; stacked on mobile. Daily/weekly/
cumulative controls change aggregation, never permissions or collection. English
UI. Use the existing theme variables, visible keyboard focus and accessible
values. No new main navigation destination or duplicate server resource view.

The calendar is the distinctive element; other metrics use simple aligned rows.
No fabricated cache tokens, chat time, historical model attribution or TTFT.
New measured per-model usage starts at installation, separately identified from
saved chat counts. Unknown token outcomes remain unknown, not estimated actuals.
Store only bounded daily aggregates, never prompt/response text or credentials;
per-user storage and authenticated endpoint with no caller-selected user.

Memory: weights + verified architecture KV layout + explicit runtime reserve,
compared with current Android available RAM. Unknown metadata produces no
positive fit claim. This is a conservative estimate, not a peak-memory guarantee;
RAM changes and the currently loaded model reduce available memory. Downloading
and storing a model does not imply it can be loaded at the selected context.

## Implemented contract

`GET /api/activity` authenticates normally and derives the user from that identity.
It has no user selector and returns no hardware, global queue or other user data.
The master has the same personal view. Profile → General → View activity opens
one modal; closing restores focus. The calendar offers daily, ISO-week-start and
cumulative aggregations in UTC, with an accessible exact-value table. Model
ranking uses the model actually passed to inference. Each inference step of a
tool loop is a model request; this is not a count of user messages.

Per-user aggregates persist atomically in app-private `activity/<hash>.json`:
last365 days, maximum4096 day/model/source buckets. Retention may shorten if
that bound is reached. No retrospective migration or guessed tokens; incomplete
outcomes are counted and reported. Chat source means `/api/jobs` or conversation
runs; API source means the Chat Completions/Messages/Responses completion adapters.
Generation wall time excludes queueing, includes prompt processing and interrupted
work; average first text means the first nonempty callback (possibly reasoning),
not a native decoder token timestamp. Rate is hidden when counts are incomplete.
Cache tokens, reading time and tool-call totals are not supplied by this ledger.
Saved chats are current families, including archived ones; stored attachments
are current files, independently of the usage period. Removing chats does not
remove measured usage. This ledger is informational, separate from key quotas.

Remote GGUF estimation runs automatically when a downloadable variant opens,
and again on reopening. Local library estimates refresh with existing polling.
The fit result uses known KV layouts only; weights + F16 KV +512MiB reserve must
fit current available RAM to say “Likely to fit”. If weights alone exceed RAM,
insufficiency is certain within that model. Missing/unsupported metadata yields
“Cannot determine”. Neither a green verdict nor a successful download guarantees
loading at peak memory. Download remains available for storage-only use.

Photos: PNG/JPEG/WebP bytes can be recognized/stored by the attachment backend,
but image prompt expansion/vision is unavailable and the composer intentionally
accepts documents only. No photo analysis or OCR support has been added here.

## Validation evidence

Host: `build/client-activity/check-final.log` passes89 groups (including new
activity persistence/isolation/measurement and model-variant refresh checks).
The suite's last HTTP stage needs a localhost socket outside the filesystem
sandbox: `http-final.log` separately PASS. No numerical baseline was recaptured.

APK `build/client-activity/apk/app-debug.apk`, SHA-256
`b5bb167de7ffbceaeb028f927468b96fde78aee8ce61dbf963724d240bd42b12`:
Android build/lint0errors7known warnings, signaturev2 and16KiB alignment PASS;
139 matching web assets and14 native libraries unchanged from8db814dd.
Installed application and instrumentation APK on the discovered USB phone.

`native/report.json`: five English pages, profile/model/presets preserved and
attachment413 PASS. `native/activity-report.json`: real remote GGUF header
estimate and automatic variant rendering, local verdicts and activity dialog
PASS. SmolLM2Q4_K_M at context512: weights105454432B + KV11796480B + reserve
536870912B =654121824B against2081935360B available at that instant. Likely fit
is an estimate; no model was downloaded, loaded or generated in this native test.
Native photos capability remains false. Screenshots are in the same directory.

Firefox157 `lan-final/browser/report.json`: real MiniCPM5 chat produced73 input
and2 output tokens, recorded and shown in the ranking/calendar. All three
aggregations, close/focus restore, native-master denial, remembered login after
full browser restart and logout PASS. Desktop/mobile in both themes captured
and visually reviewed. Mobile resize keeps the latest day visible. Exact
installed APK hash verified, temporary client/data/usage aggregates removed;
final profile/model/presets comparison and idle queue PASS. Summary `report.json`.
The earlier d63b candidate is retained in first-candidate; only b5bb is final.

# Cleanup audit: tools/, docs/, top level and build/

Read-only audit, 13 December 2026. Only this file was written. Nothing was edited,
moved or deleted; no ADB or phone command was run. Other agents are editing the
tree, so the untracked lists are a snapshot.

Sizes are allocated disk space (`du`), in MiB. Apparent size is misleading for
`build/android-model-storage-host` (item 5.4).

## 0. Decision needed first

the coordination note says "Nessuna cancellazione di pesi o backup per creare
headroom" (no deletion of weights or backups to create headroom). `project instructions file`
allows pruning old backups and PC weight copies under conditions. The two conflict.
Until the user decides, items marked **USER** are blocked. **SAFE** items are only
regenerable caches, empty directories, or files with no reference anywhere.

Rules applied: no phone or ADB action; nothing on the phone is touched. `vault/` is
a diary: it was not used as evidence and is not proposed for deletion. No verified
contradiction between vault notes and code was found, so no vault section is listed.

## 1. Totals

| Group | MiB | Status |
|---|---:|---|
| `build/backups`: dry-run delete set (606 dirs) minus 4 IDs cited by docs | about 3,150 | USER (5.5) |
| `.tools/venv-convert` (no reference anywhere) | 1,232 | verify, then delete |
| `build/` dirs with no doc or tool reference, 2 MiB or more (71 dirs) | 931 | verify per dir (5.4) |
| `build/stable-diffusion` CMake tree (regenerable, 1 reference) | 1,313 | verify |
| `build/hexagon/sdk` and `hexagon/logs` (1 reference, "not integrated") | 803 | verify |
| `build/tmp`, `tools/**/__pycache__`, top-level logs | about 78 | SAFE when no run is active |
| Empty stray directories at top level (7) | 0 | SAFE |
| PC weight copy `build/x10/portable-bench/sd15.gguf` | 1,494 | USER; no phone install recorded |

Excluding USER items, verify-then-delete and SAFE items total about 3,000 MiB. The
16 GB `build/` figure is mostly backups (4,457), `x10` (3,303), and the two large
CMake/SDK trees above.

## 2. Top 15 actions (in order)

1. **Wire in** `tools/poll_backoff_checks.mjs` and `tools/code_run_card_checks.mjs`
   in `tools/check-web.sh`. Both PASS today (3.1).
2. **Wire in or retire** `ChatKindChecks` and `ToolCallIdChecks` (Kotlin, have
   `fun main`, no runner). Verify first, then add to `tools/kotlin-checks.txt`.
3. **SAFE**: remove the 7 empty stray directories under `include/` and `src/` (5.1).
4. **SAFE**: remove Python bytecode caches (`tools/__pycache__`, `tools/eval/__pycache__`,
   `tools/ci/__pycache__`).
5. **USER**: prune `build/backups` with `tools/backup-prune.py`, after keeping the 4
   cited IDs (5.5).
6. **Verify, then SAFE**: delete `.tools/venv-convert` (1,232 MiB, no references).
7. **Verify**: archive or delete the 71 unreferenced `build/` dirs of 2 MiB or more,
   after a hash manifest (5.4). Dirs named assistant-named, assistant-named or `closed-` are
   historical coordination evidence; keep the manifest.
8. **Verify**: remove the zero-reference orphan tools (3.2) with `git rm` so they stay
   in history. Do not commit unless the user asks.
9. **Fix headers**: `status record:3` says "Aggiornato il 2 dicembre 2026" but sections
   run to 07/12/2026. `roadmap record:132` says "Aggiornato il 20 ottobre 2026" mid-file
   while the top section is 07/12/2026 (6.1).
10. **Archive** finished one-offs `docs/restructure-work.md` (13 Oct) and
    `docs/continuation-work.md` (14 Oct). Both are gitignored: copy with hash first.
11. **Delete the stub** the coordination stub (10 lines, says the chat moved to
    `chat/`). No inbound link found.
12. **Consolidate** the untracked design-research set and `design-audit.md` into
    `design.md` or one archived file (6.3).
13. **Consolidate** the split plans: `plugins-plan*.md` (3 files) and
    `system-prompt-plan*.md` (2 files), all untracked (6.3).
14. **Neutral naming** (wording only, endpoints unchanged): section 4.
15. **Dead references and commit blocker**: fix the dead doc references (6.2). Also
    `tools/check.sh` and `tools/check-native.sh` call untracked files (for example
    `tools/android_thermal_checks.sh`, `tools/design_tokens_checks.mjs`,
    `tools/image_*.mjs`); 17 untracked files are in `tools/`. The owner must add them
    or the published tree fails.

## 3. tools/

### 3.1 Scripts not called by any runner

Runners checked: `tools/check.sh`, `check-web.sh`, `check-native.sh`,
`kotlin-checks.txt`, `kotlin-checks-run.sh`, `shutdown_checks.sh`, the
`android_*_checks.sh` scripts (JVM host checks despite the name), `batch-host-tests.sh`,
`streaming-host-tests.sh`.

| File | Result | Action |
|---|---|---|
| `tools/poll_backoff_checks.mjs` | PASS ("429 honoured with Retry-After ...") | wire in to check-web.sh |
| `tools/code_run_card_checks.mjs` | PASS ("language, source, status ... always shown") | wire in to check-web.sh |
| `tools/markdown_redos_checks.mjs` | PASS (4 inputs within 1.5 s); untracked | wire in once tracked; owner confirms |
| `ChatKindChecks`, `ToolCallIdChecks` (Kotlin, `fun main`) | not run | verify, then add to kotlin-checks.txt |

Other Kotlin `*Checks` files without `main` are fixtures or are run through named
classes (`HybridApiChecks`, `HybridHeaderChecks`, `ShutdownChecks`,
`McpWireFixtureChecks` are wired through other runners).

Run command used: `.tools/node/bin/node --experimental-global-webcrypto tools/<file>`.

### 3.2 Orphan tools (no reference outside build/, .tools/, chat/, vault/)

Checked by filename and stem. Every Python orphan was AST-parsed to confirm imports;
`cdp`, `revision_session`, `revision_run`, `history_fixture` and `bidi` resolve
through `tools/eval/` via `sys.path`.

| Family | Files (all tracked, all orphan) | Hard-coded issues | Action |
|---|---|---|---|
| `*-final.py` | admission, global-activity, history, job-deadline, kv-cache, lifecycle, revision | `/sdcard/Download`, `/data/local/tmp`, `build/<one-off>` | delete as a family, after owner confirms no pending revision |
| `*-target.py`, `*-lan.py`, `*-recovery`, `*-capacity`, `*-compatibility`, `*-native-document` | admission-lan/target, global-activity-target, history-(capacity, compatibility, lan, native-document, recovery, target), job-deadline-target, lifecycle-stop-target, maintenance-guard-target, policy-restart-target | fixed port 9396 | delete as a family |
| `revision-*.py` | postfix, protocol, question, ui | fixed ports 9382-9385 | delete; then re-check `tools/eval/revision_run.py` and `revision_session.py` |
| `*-ui-smoke.py` and smokes | attachment, chat-actions, client-activity, hub-fit, image, history-search, kv-cache, math-model, math-ui, message-hold, models-layout, navigation, prompt, status-hardware, skills_ui_smoke.py, tool-recovery | write to `build/x10/...` (image, skills) | delete; `tools/eval/*-ui.js` may become orphan (second pass) |
| Others | browser-preview.sh (reads `build/dev-address`), fetch-model.py, kv-cache-release.py, preserved-metadata.py, release-audit.py (reads `build/legal-packaging`), verify-cost-table.py, user-chat-audit.py | user-chat-audit reads the master's saved chats: privacy-sensitive | delete; keep fetch-test-model.py (cited by status record) |
| Untracked | `tools/markdown_redos_checks.mjs` | none | owner decides |

Other hard-coded values: `tools/eval/state_snapshot.py` fixes port 9363 (referenced
by eval code). No `adb -s <serial>`, no `/home/` path and no device index in tracked
tools. Test fixtures use origin `https://192.0.2.10:8443`
(`tools/native_checks.mjs:51`, `tools/native_bootstrap_checks.mjs:23`), the old
default port named in the requirements; verify whether the test needs it, else use 8080.

### 3.3 Duplicates and overlaps

| Pair | Finding | Action |
|---|---|---|
| `fetch-model.py` vs `fetch-test-model.py` | both download a pinned GGUF with SHA checks; the generic one is orphan, the other hard-codes Qwen3-0.6B and is cited only by status record | keep generic, retire hard-coded after docs update (verify) |
| `ci/prepublish-scan.sh` vs `ci/prepublish_scan.py` | thin wrapper, cited by build-ci.md | keep |
| `tools/bootstrap.py` vs `tools/ci/bootstrap.sh` | `bootstrap.py` runs the `.sh`; CI calls the `.sh` | keep; document as one flow |
| `build-batch-phone-bench.sh` + `native/batch-phone-bench.cpp` | referenced only by the .cpp comment; phone bench, no runner | verify, probably retire |
| `app_backup_*.py` vs `app-backup.py` | imported by the CLI and checks; not duplicates | keep |
| `android_*_checks.sh` (6) | consistent pattern, all in check.sh | keep; do not rename now |

### 3.4 Versioned and one-off names

No tool file is named `x10`, `v28` or `closed-backup-checkpoint`. Such names appear
in `build/` directories (5.4) and in the `-final`, `-target` and `-round` names of 3.2.

## 4. Neutral naming (project instructions file, Revisione 20 ottobre)

No assistant or model-vendor credit was found in `docs/`, `tools/`, `web/`,
`core/src/main`, `gateway/src/main` or `native/`, except the rows below. Kept on
purpose: `gson`, `com.google.*`, `dl.google.com` (SDK URL), Google Fonts provenance,
Bouncy Castle licence text, and model family names in test fixtures (data).

| Location | Text | Action |
|---|---|---|
| `README.md:30,35,106` | vendor-named format labels | reword as "chat-completions-style" / "messages-style" / "chat-completions format"; keep endpoints |
| `docs/api.md:37` | vendor-named compatibility label | reword to "compatibili con lo standard chat-completions" |
| `gateway/.../ImageRoutes.kt:8,15,22,24,62,65,86`, `ImageGeneration.kt:3`, `ImageEngine.kt:52`, `SamplingFields.kt:3` | comments and identifiers (former vendor-named identifier prefix) | renamed to `standardImages*`; no behaviour change (run gateway checks) |
| `native/sampling.hpp:17-18` | comments with a vendor-named style label | reworded to "chat-completions style" |
| `docs/speculative-decoding.md:43` | "DeepSeek-V3 reports ..." | reword or keep as a cited figure with citation |
| `docs/architecture.md:159` | `developers.google.cn` LiteRT link | verify whether LiteRT is an adapter name in code; else keep as runtime reference |
| `docs/adreno-6xx-kernels.md:116`, `docs/gpu-acceleration.md:250,285` | Google blog and "Google, 2023" citations | keep as citations |
| `status record:2214,3625` (ignored) | "the vendor", "skill-creator from the vendor" | internal; already neutral |
| `core/.../NodeInstructions.kt:15` | the other recognised instruction file names | keep: required file names |
| `build/` dir names with assistant-named (about 91 dirs, 234 MiB) | assistant names in local evidence | gitignored; retire with the dirs |

## 5. Top level and build/

### 5.1 Top level

| Path | Size | Evidence | Action |
|---|---:|---|---|
| `include/llama.h/` | 0 | empty dir, created 7 Dec 20:42 | SAFE rmdir |
| `src/llama.cpp/`, `src/llama-model.cpp/`, `src/llama-model.h/`, `src/llama-two-pass-head.cpp/`, `src/llama-two-pass-head.h/`, `src/models/` | 0 | empty dirs, same timestamp, no tracked files | SAFE rmdir |
| `scratchpad/` | 0 | empty, excluded by `.git/info/exclude` | keep |
| `local instructions copy` | 2.4 KB | excluded; imports `the project instructions file` | keep |
| `BUG-HUNTING.txt` | 80 KB | gitignored, 9 Dec | owner decides |
| the coordination note | 238 lines | under the 1000-line rotation limit | keep |

Command for the empty directories only: `find include src -mindepth 1 -type d -empty -delete; rmdir include src 2>/dev/null; true`

### 5.2 Inventory by directory

| Directory | MiB | Class |
|---|---:|---|
| `.tools` | 5,612 | toolchains (keep), caches (5.3) |
| `.gradle-home` | 1,068 | Gradle caches; regenerable but needed offline; keep |
| `build` | about 16,000 | mixed (5.4) |
| `web`, `native`, `tools`, `docs`, `test-fixtures` | about 24 | sources; keep |

### 5.3 `.tools` caches

| Path | MiB | Evidence | Action |
|---|---:|---|---|
| `.tools/venv-convert` | 1,232 | Python 3.14.10 venv; no reference in tools, docs, native, .github or status | verify, then delete |
| `.tools/archives` | 137 | archives named by `tools/ci/bootstrap.sh` | keep (re-download cost) |
| `.tools/downloads` | 71 | includes `llama-8bb3cf0....zip` (40), a Node index | verify whether bootstrap reads this copy; if not, stale |
| `.tools/references` | 222 | read-only references (unsloth tree, skill-creator original) | keep |
| toolchains (android-sdk, jdk, gradle, node, stable-diffusion.cpp, llama.cpp) | about 3,700 | pinned | keep |

### 5.4 build/ classes

| Class | MiB | Items | Action |
|---|---:|---|---|
| Backups | 4,457 | 632 timestamped dirs, 4 `prune-*.json` | 5.5 |
| Named evidence | `x10` 3,303, `native` 838, `model-stability` 775, `native-libs` 427, `gpu-bench` 356 | 3 to 19 doc references each | keep; archive `x10` only after owner check |
| Regenerable trees | `stable-diffusion` 1,313, `hexagon/sdk` 703 | 1 reference each | verify |
| Unreferenced dirs | 931 (71 dirs of 2 MiB or more) | zero doc, tool, native or README references | verify per dir |
| Historical assistant-named or `closed-` dirs | 320 (117 dirs) | coordination evidence; some referenced | manifest, then retire |
| Top-level logs | 4.3 (71 files) | `*.log` at build root | archive after manifest |
| Scratch `build/tmp` | 73 | tools set `TMPDIR` here | SAFE when no run is active |
| Sparse fixtures `android-model-storage-host` | 18 real; about 720 GiB apparent | 38 `run-*` dirs; 1.5 GB `.gguf` files, 8 blocks each | SAFE after last run; measure with `du`, not `--apparent-size` |

Largest unreferenced dirs (MiB): sd-host 168, neon-gemm 105, question-lossless-tests 51,
structured-grammar-host 44, sqlite-host-asan 35. The other 66 are reproducible with
the command in section 7. Keep `build/model-stability/private-v34-after-start-*`
(613 MiB) and `build/x10` until V34 evidence rules allow otherwise.

### 5.5 Backups: retention state and policy

`build/backups` holds 632 backup directories (4,457 MiB) plus 4 `prune-*.json`
records, dated 22 Nov to 13 Dec 2026. `tools/backup-prune.py` already implements a
policy: keep the newest 10, the newest backup of each UTC day, and anything younger
than 1 hour. Dry run (no write): keep 26 (1.25 GiB), delete 606 (3.10 GiB), skip the
4 records.

Four cited backups fall in the delete set and must stay: `20261202T182727Z`,
`20261202T182944Z`, `20261211T091129Z`, `20261211T221523Z` (about 18 MiB). The tool
has no keep-list option. Add one, or move the 4 cited IDs to `build/backups-keep/`.
Thirteen cited IDs no longer exist (pruned earlier).

```
python3 -I tools/backup-prune.py            # dry run: check keep list
python3 -I tools/backup-prune.py --apply    # writes prune record, then deletes
```

Blocked until the user decides (section 0). Before deleting, record the list:
`ls build/backups > build/backups-manifest-<UTC>.txt`.

## 6. docs/

### 6.1 Headers

| File | Problem | Action |
|---|---|---|
| `status record:3` | "Aggiornato il 2 dicembre 2026" but sections run to 07/12/2026 (line 11) | set header to newest section date |
| `roadmap record:132` | "Aggiornato il 20 ottobre 2026" mid-file; top section is 07/12/2026 (line 3) | move date to header, set to newest section |

Both files are gitignored, so they are not in the published tree.

### 6.2 Dead references

Checker (scratch script, run over `docs/**/*.md`, `README.md`, `project instructions file`,
`local instructions copy`, `THIRD_PARTY_NOTICES.md`): markdown links, 0 broken. Backticked paths gave
95 hits; about 70 are bare Kotlin names that exist under
`core/src/main/kotlin/nodellm/...`. Real dead references:

| Reference | Location | Note |
|---|---|---|
| `native/report.json`, `native/preservation.log`, `native/access-report.json`, `native/activity-report.json` | `browser-access.md:51,57`; `client-activity-plan.md:75,76`; `english-interface.md:35`; `status record:3511,3551,3568` | evidence not in tree; point to `build/` or drop |
| `web/icons.js` | `design-audit.md:70` | removed or renamed; verify |
| `the removed upstream skill-creator copy` | `status record:5823` | removed per AGENTS Revisione 20 ottobre; keep as history only |
| `docs/backend/OPENCL.md` | `gpu-acceleration.md:269` | not in tree |
| `src/llama-context.cpp`, `src/llama-kv-cache.cpp` | `kv-cache.md:155,161` | upstream paths; say `.tools/llama.cpp/src/...` |
| `android/app/build/outputs/apk/release/app-release.apk` | `build-ci.md:100` | generated; OK if built |

`tools/call`, `tools/list`, `tools/mtmd` in `api.md`, `status record`, `attachments.md`
are MCP method names, not paths.

### 6.3 Duplicated, overlapping or finished documents

Tracked docs: 68. Untracked, not ignored: 11 (design research, plugins, system prompt,
determinism audit). Gitignored internal docs are listed in `.gitignore:13-30`.

| Set | Files | Finding | Action |
|---|---|---|---|
| Finished one-offs | `restructure-work.md` (26 lines), `continuation-work.md` (30) | completion reports, gitignored | archive with hash |
| Stub | the coordination stub (10, untracked) | points to `chat/`; no reader | delete |
| Design research | `design-research.md`, `-findings-a`, `-findings-b`, `-recommendations`, `design-audit.md` (untracked; last is orphan) | overlap `design.md` (current direction) | merge into `design.md` or one archive |
| Plugins | `plugins-plan.md` (214), `-design` (175), `-mcp-ux-roadmap` (120); untracked | split by "part"; no inbound links between parts | merge |
| System prompt | `system-prompt-plan.md` (240), `-proposal` (226); untracked | "part 1" and "part 2" | merge |
| Model evaluation | `model-eval.md` (52, 14 Oct), `model-quality-evaluation.md` (60, 18 Oct); gitignored | same subject, different dates | keep later, archive earlier after check |
| Lifecycle | `background-lifecycle.md`, `lifecycle-reliability.md` | different topics, similar names | verify |
| Orphans | `determinism-audit.md` (335, untracked), `adreno-6xx-kernels.md` (119, tracked), `limite-performance.md` (104, ignored) | no inbound references | keep as research or archive |

These are structural findings; no pair was compared line by line. The status/roadmap
pair is the main contradiction risk and needs the header fix in 6.1.

Contract documents named in project instructions file (`agent plan document`, `model-stability.md`,
`revision-16-*.md`, `work-*.md`, `model-tools-plan.md`, `chat-moderna.md`) all exist: keep.

## 7. Commands for a later agent

Hash manifest before deleting a build dir:
`find build/<dir> -type f -exec sha256sum {} + > build/<dir>.manifest.sha256; du -sk build/<dir>`

Reference check for a build dir (0 means unreferenced, then manifest and delete):
`grep -rlF -- "build/<name>" docs tools native README.md project instructions file | wc -l`

Orphan tool (zero references): `git rm tools/<file>` (stages only; no commit).
Link checker: recreate the scratch script (markdown links and backticked paths).

## 8. Validation and limits

Ran on host: `poll_backoff_checks.mjs` (PASS), `code_run_card_checks.mjs` (PASS),
`markdown_redos_checks.mjs` (PASS), `tools/backup-prune.py` dry run (no write), AST
parse and import resolution of the Python orphans, markdown and path link check,
`git ls-files` and `git check-ignore` for status.

Not run: Kotlin host checks (`compile_workspace` rebuilds the tree), the full
`tools/check.sh`, any ADB or phone command. `ChatKindChecks` and `ToolCallIdChecks`
were not executed, so "verify" applies. The dry run may have refreshed bytecode in
`tools/__pycache__`; no source file was changed.

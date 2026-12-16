# Web and route cleanup audit (dead, obsolete, duplicated code)

Status: read-only analysis, 2026-12-13. No source, test, route or build file was changed.
This file is the only artifact written. Nothing here is a deletion approval: each item
lists the evidence, the risk and the checks to rerun before a later agent acts on it.

Snapshot caveat: at audit time `git status` showed 38 modified and 7 untracked files under
`web/` (untracked: `chat-empty-state.js`, `chat-kind-view.js`, `chat-kind.js`,
`history-kind.js`, `image-back-to-text.js`, `image-params.js`, `image-run.js`) and
`WebAssets.kt` modified. Items that touch those files are marked **WIP** and must be
re-checked after the owning change is committed.

## 1. Method and scope

Scope: `web/*.js` (165 modules), `web/*.css` (17), `web/index.html` and
`web/sandbox-frame.html`, and the route tables in `gateway/.../WebAssets.kt` and
`MathAssets.kt` (264 route entries). Consumers checked: `web/`, `tools/` (mjs, js, py, sh),
`gateway/src`, `docs/`.

Throwaway scripts lived in the session scratchpad (not in the repo). They are
reproducible with the commands in section 9. Analysis is regex based, not AST based.
Each category below states its limits.

Checks run and their results:

| Check | Result |
|---|---|
| `tools/asset_import_checks.mjs` (run) | passes: routed imports, stylesheets, fonts, no orphan modules |
| Import graph: static, dynamic, CSS `@import`/`url()`, HTML `src`/`href` | 184 files in `web/` (165 js, 17 css, 2 html), all reachable from `index.html`, `app.js`, `native-bootstrap.js`, `sandbox-frame.html` |
| Modules without importer (orphans) | 0 |
| Files on disk without route / routes without file | 0 / 0 |
| Duplicate keys or values in the route tables | 0 |
| Unused imports (named, default, namespace) | 0 (two regex hits were false positives) |
| Unused top-level declarations (name appears once in its file) | 0 real hits (the 6 hits checked were spread-syntax or named function expressions) |
| Commented-out code (line comments and block comments holding code) | 0 found; comments are prose |
| Feature flags that are constant (`const X = true`, `if (false)`, `|| true`) | 0 |
| `console.log` / `debugger` / TODO / FIXME / deprecated markers | 0 |
| Legacy storage-key migrations (`localStorage` keys in `web/`) | none found; only `nodellm-theme` and `nodellm-client-access-v1` (version 1, no older-key reader) |

## 2. Counts per kind

| Kind | Count | Notes |
|---|---|---|
| dead (no consumer at all) | 1 export, 3 custom properties, 5 DOM ids | D-01, D-05, D-08 |
| dead in product, used only by tests | 3 exports (`forgetVariants`, `forgetSandboxLanguages`, `remembered`) | D-02, D-03, D-04 |
| export that needs no `export` (internal use only, or only test use) | 6 with zero consumers, 44 named test-only imports, 1 re-export hop | N-02 to N-07a |
| obsolete compatibility path | 1 candidate (verify); the other compat paths found are kept (persisted data or live producers) | C-01, section 6 |
| duplicated logic (clusters) | 14 | D-01 to D-14 |
| CSS unused class selectors | 0 after dynamic-name check | section 5 |
| CSS unused keyframes / fonts | 0 / 0 | section 5 |
| CSS duplicated token block | 1 (dark block in `palette.css`) | S-01 |
| tests that only exercise dead or obsolete behaviour | 5 files, see section 7 | T-01 to T-05 |
| orphan modules, unused imports, commented code, flags | 0 each | section 1 |

Most "dead" items in this tree are small. The real cleanup value is in duplication (section 4).

## 3. The safest deletions (ordered, safest first)

Only 10 items qualify as safe now. The audit found little dead code, so the list is shorter than 15.
The next group (section 8) needs test edits or a behaviour decision; those are not safe.
Each item below needs only the listed check. None changes a route.

1. **D-01** `web/chat-kind.js:2` `export const KINDS`: zero references in `web/` and `tools/`. WIP file: re-check after commit.
2. **D-08** DOM ids with no selector, script, or test reference: `forget-form` (`admin-pages.js`), `app-confirm-dialog` (`confirm-dialog.js`), `image-negative`, `image-sampler`, `image-cancel` (`image-chat.js`). Remove only the `id` attribute, not the element. The `image-*` ids are WIP.
3. **N-02** `web/chat.js:20-21` `beginImage`, `replaceImage`: used only inside `chat.js` (passed through `imageChat.bind`, which `image_chat_checks.mjs` imports). Remove `export`. Rerun `image_chat_checks.mjs`, `image_chat_race_checks.mjs`, `image_back_to_text_checks.mjs`.
4. **N-03** `web/chat.js` `paint` export: 21 in-file uses, no named or dynamic importer in `web/` or `tools/`. Remove `export`. Rerun `conversation_output_checks.mjs`, `web_chat_checks.mjs`.
5. **N-04** `web/work-layout.js:3` `button`: in-file use only, no importer. Remove `export`. Rerun `work_layout_checks.mjs`, `asset_import_checks.mjs`.
6. **N-05** `web/image-run.js:5` `POLL_MILLIS`: in-file use only. Remove `export`. WIP file.
7. **N-06** `web/chat-kind.js:3` `FILTERS`: in-file use only (`validFilter`). Remove `export`. WIP file.
8. **D-12** `web/menu-place.js:18` inner `const clamp`: identical to the module-level `clamp` on line 3, so it only shadows it. Delete line 18. Rerun `menu_place_checks.mjs`, `dialog_placement_checks.mjs`.
9. **D-03** `web/attachment-upload.js:5` `const pause`: identical to `export const pause` in `web/poll-backoff.js:9`. Replace with the import. Rerun `attachment_upload_checks.mjs`, `attachment_lifecycle_checks.mjs`, `image_attachment_checks.mjs`.
10. **N-07a** `web/message-renderer.js:2` `export {splitReasoning}`: its only consumer, `web/chat-context.js:2`, imports it through this module. Point that import at `./message-reasoning-split.js`, then delete the re-export. Rerun `continuation_fallback_checks.mjs`, `reasoning_split_checks.mjs`, `web_chat_checks.mjs`.

Rerun set for any item in this group:
`.tools/node/bin/node --check web/<file>` for each touched file,
`.tools/node/bin/node tools/asset_import_checks.mjs`, `python3 tools/web_asset_serving_checks.py`,
then the named test files (`.tools/node/bin/node tools/<name>.mjs`; add `--experimental-vm-modules`
for the ones marked so in `tools/check-web.sh`). No route change for any item here.

## 4. Duplicated logic (clusters, with proposed homes)

Each cluster lists every copy with `file:line`, the proposed single home, the API and the risk.

**D-01 DOM element builders (16 copies, three argument orders). Risk M.**
Copies: `code-find.js:2` (tag, className, text); `code-view.js:5` (tag, className); `file-history.js:5`
(tag, className, text); `deleted-files.js:4`, `file-rows.js:4`, `diff-view.js:4`,
`file-viewer-bar.js:3` (exported), `activity-view.js:2`, `image-back-to-text.js:12` (exported,
imported by `image-chat.js:6`), `model-library.js:8` (exported, imported by `model-download.js`,
`model-vision.js`, `model-variants.js`), all (tag, text, className); `model-context.js:11` and
`admin-keys.js:12` named `node`; `message-markdown.js:11` and `message-code.js:33` (tag, text);
`message-blocks.js:1` (tag); `message-diagram.js:8` `html` (plus `svg` at :7).
Also copies of `button`: `file-rows.js:5`, `file-viewer-bar.js:4`, `admin-keys.js:62`, `work-layout.js:3` (different signature: label, action, notify, className).
Home: `web/dom.js` with `element(tag, text?, className?)` and `button(label, action, className?)`.
Risk M because the argument order differs: a positional swap still runs, it just renders the wrong text as a class name.
Migrate file by file, and prefer an options object (`element(tag, { text, className })`) so every call site is explicit. Rerun the module tests that render these
(`a11y_hidden_checks.mjs`, `file_list_checks.mjs`, `file_tree_checks.mjs`, `file_viewer_checks.mjs`,
`diff_checks.mjs`, `activity_checks.mjs`, `content_block_checks.mjs`, `code_run_card_checks.mjs`, `image_chat_checks.mjs`).
Route: add `"/dom.js" to "dom.js"` in `WebAssets.kt`.

**D-02 Byte formatters (8 copies, 4 styles). Risk M.**
`model-library.js:5` `bytes` (GiB 2 dp or MiB 1 dp, exported, used by three modules);
`model-memory.js:1` `bytes` (null -> "Unknown", MiB 1 dp); `model-runtime.js:1` `bytes` (null -> "Not allocated");
`status-hardware.js:1` `bytes` (GiB 1 dp or MiB 0 dp, null -> "Unavailable"); `model-cache.js:55` `mib` and
`model-kv-formats.js:2` `mib` (identical, MiB 0 dp); `attachment-view.js:4` `size` (KiB 1 dp);
`file-rows.js:6` `size` (divides by 1024 but labels the result "KB": label bug, verify).
Not a copy: `message-tool.js:18` `bytes` is a UTF-8 byte count.
Home: `web/format-bytes.js` with `formatBytes(value, { unknown, precision, unit })`.
Rerun `model_memory_checks.mjs`, `model_cache_checks.mjs`, `model_kv_format_checks.mjs`, `model_library_checks.mjs`,
`model_download_checks.mjs`, `status_hardware_checks.mjs`, `file_viewer_checks.mjs`, `image_attachment_checks.mjs`.

**D-03 `pause` helper (2 copies). Risk L.** `attachment-upload.js:5` and `poll-backoff.js:9`. Home: `poll-backoff.js`.

**D-04 Polling loops (6 copies). Risk M.** Same shape: `let timer; async function refresh(){...; if (active) timer = setTimeout(refresh, N)}` plus a stop function.
Copies: `status-page.js:53` (2000 ms), `models-page.js:107` (2000 ms), `tool-approvals.js:25` (2000 ms),
`admin-state.js:106-113` (2000 ms when hidden, 10000 ms visible), `node-settings-state.js:121` (1000 or 5000 ms),
`work-run.js:16` (poll with run state). `poll-backoff.js` already owns `throttleDelay` and `pause`.
Home: `web/poll-loop.js` with `startPolling({ tick, delay: () => ms, isActive })` returning `stop()`.
Rerun `status_poll_checks.mjs`, `status_hardware_checks.mjs`, `admin_keys_checks.mjs`, `admin_identity_checks.mjs`,
`model_library_checks.mjs`, `tool_approvals`-related `approval_outcome_checks.mjs`, `work_run_checks.mjs`. Route: add `poll-loop.js`.

**D-05 Long-press / press-and-hold (2 implementations, different timings). Risk H.**
`history-hold.js:4-12` `holdable(button, open)`: 500 ms, any pointer, returns a "was held" reader; used by
`history-drawer.js`, `work-layout.js`, `work-ui.js`. `message-hold.js:5-34` `bind(list, open)`: 600 ms, touch and pen only,
capture-phase click suppression, scroll cancellation; used by `message-actions.js:5`.
The two thresholds differ (500 vs 600 ms) with no stated reason (verify intent). Proposal: one
`web/press-hold.js` primitive with two thin adapters. Risk H because gesture behaviour is user-visible on the phone.
Rerun `message_hold_checks.mjs`, `history_hold`-related `history_removal_checks.mjs`, `project_hold_checks.mjs`,
`back_navigation_checks.mjs`, and any eval that clicks rows.

**D-06 Clipboard copy (4 copies, 3 feedback styles). Risk L.**
`message-actions.js:56` (note "Copied."); `message-code.js:44` (button label "Copied"); `file-viewer.js:79` (note "Copied");
`admin-state.js:42` (no feedback). `message-actions.js:21` also exports `copyText(message)`, which means
"message text", not clipboard: rename it to avoid a name clash with the proposed helper.
Home: `web/clipboard.js` with `copyText(text): Promise<boolean>`.
Rerun `chat_action_checks.mjs`, `code_run_card_checks.mjs`, `content_block_checks.mjs`, `file_viewer_checks.mjs`, `admin_keys_checks.mjs`.

**D-07 Auto-hiding notices (2 copies). Risk L.** `app.js:27` `toast(message)` (hides after 5000 ms, shared `#toast`);
`model-library.js:7` `notice(node, message, ms = 4000)` (clears only if the text is unchanged). Home: `web/notice.js`
with a single timer policy. Rerun `model_library_checks.mjs`, `chat_action_checks.mjs`, `english_checks.mjs`.

**D-08 JSON POST helpers (5 wrappers; 57 inline `body: JSON.stringify` in 34 files). Risk M.**
Wrappers: `file-actions.js:3` `post(client, projectId, operation, body)`; `history-transfer.js:4` `post(client, path, data)`;
`chat-archive.js:2` `send(state, path, body, method)`; `models-page.js:23` `send(path, body, method, {rethrow})` (DELETE special case);
`node-settings-state.js:29` `send(method, path, body, done)`.
Home: `web/client-json.js` with `requestJson(client, method, path, body?)`; `api.js` stays the only fetch site (verified: `fetch(` appears only at `api.js:40`).
Rerun `history_transfer_checks.mjs`, `chat_archive_checks.mjs`, `project_move_checks.mjs`, `model_budget_checks.mjs`, `node_skills_ui_checks.mjs`, `project_memory_ui_checks.mjs`.

**D-09 Tool label maps (2 maps, overlapping). Risk M.**
`tool-controls.js:8` `labels` (6 entries) and `message-tool.js:12` `labels` (about 30 entries). Overlaps: `web.search`
("Web search" in both), `code.run` ("Code execution" in both), `browser.open` (`tool-controls.js`: "Browser"; `message-tool.js`:
"Open web page"). The two labels disagree for the same tool (verify which the user should see).
Home: `web/tool-labels.js` with `toolLabel(name)`.
Rerun `tool_controls_checks.mjs`, `tool_card_checks.mjs`, `tool_checks.mjs`, `project_tool_checks.mjs`.

**D-10 Render-if-changed stamps (4 copies). Risk L.** `message-renderer.js:17-19`, `model-runtime.js:21-22`,
`models-page.js:103`, `model-threads.js:65-67`: each builds `JSON.stringify([...])` and skips painting when `dataset` holds the same value.
Home: `renderIfChanged(root, key, stamp, paint)` in `web/render-stamp.js`. Rerun `message_window_checks.mjs`, `model_threads_checks.mjs`, `model_runtime_checks.mjs`.

**D-11 Date, time and number formatters (about 10 sites, 2 locales). Risk L.**
`admin-keys.js:10` `date` (`en`, short), `admin-keys.js:11` `number`, `admin-keys.js:37` (inline), `file-history.js:21`
(`en`, medium/short), `model-threads.js:39` `when` (`en-US`), `activity-data.js:2` `dayLabel` (UTC) and `:24` `number`,
`model-context.js:4` `tokens` (`en-US`), `models-page.js:34` and `model-variants.js:21` (inline), `knowledge-ui.js:29` (inline).
`en` and `en-US` are mixed. Home: `web/format.js` (`formatDate`, `formatNumber`, `formatTokens`), one locale, `en`.
Rerun `activity_checks.mjs`, `model_context_checks.mjs`, `model_threads_checks.mjs`, `english_checks.mjs`.

**D-12 `clamp` duplicated in one file. Risk L.** `menu-place.js:3` and `:18` (identical). See safe item 8.

**D-13 Two syntax highlighters (token types and CSS classes differ). Risk H. Highest value.**
Chat code blocks: `message-code.js:9-31` `tokens()` (regex lexer, languages set at line 12, classes `syntax-${kind}`, `append()` at :34
used by `message-markdown.js:10`). File viewer and tool code: `code-tokenize.js:61` `highlight()` (scanner with per-language
rules from `code-languages.js`, classes `tok-${type}` in `code-view.js:11`). Also `code-markup.js` (`scanHtml`, `scanMarkdown`) is
used only by `code-tokenize.js`.
Two lexers mean two language lists (`message-code.js:6-12` and `code-languages.js`) and two colour sets (`chat-shell.css` `syntax-*`,
`file-editor.css` `tok-*`). Proposal: `message-code.js` `append()` calls `highlight()` and maps token types to one CSS class family.
Language coverage must be compared first: `message-code.js` covers LaTeX and math (`operator` kind), `code-tokenize.js` covers others.
Rerun `code_highlight_checks.mjs`, `content_block_checks.mjs`, `code_run_card_checks.mjs`, `file_viewer_checks.mjs`, `math_checks.mjs`, `rendering_checks.mjs`, `markdown_redos_checks.mjs`.

**D-14 Dark token block written twice in `palette.css`. Risk M.** `palette.css:14-23` (`:root[data-theme=dark]`) and
`palette.css:24-31` (`@media(prefers-color-scheme:dark){:root:not([data-theme])}`) carry the same 30-odd token values; the file comment says
they "must stay identical". Options: set `data-theme=dark` from `theme.js` when the OS is dark (remove the media copy), or
keep the copy and let `theme_tokens_checks.mjs` assert equality. Rerun `theme_tokens_checks.mjs`, `theme_checks.mjs`,
`theme_sync_checks.mjs`, `theme_picker_checks.mjs`, `design_tokens_checks.mjs`, `css_interaction_checks.mjs`.

Priority order for implementation (most value first): D-13, D-01, D-02, D-04, D-05, D-08, D-06, D-07, D-09, D-14.
Lower value: D-03, D-10, D-11, D-12.

## 5. CSS

- **Unused class selectors: 0 after dynamic-name check.** A literal scan lists 29 classes that never appear as a
  quoted string in `web/*.js|html`. All are produced by templates:
  `level-${level}` (`activity-view.js:13`, classes `level-1..4`), `chart-s${s}` (`message-chart.js:54`, `chart-s0..7`),
  `syntax-${token.kind}` (`message-code.js:49`), `tok-${token.type}` (`code-view.js:11`),
  `diff-${op.type}` (`diff-view.js:21`: `diff-add`, `diff-del`, `diff-hunk`), `diagram-${node.shape}`
  (`message-diagram.js:52`: `diagram-diamond`), and `katex-display` (generated by vendored KaTeX).
  The `syntax-*` and `tok-*` families are live but duplicated (D-13).
- **Unused custom properties: 3** (`--lime-soft`, `--avatar`, `--avatar-bg`): defined in every theme block of `palette.css`
  and `themes.css`, no `var()` or `setProperty` use. Tests enforce them (see T-04), so removal is D-05-style work:
  remove from 7 theme blocks, `tools/theme_palette_lib.mjs:8`, and the contrast pairs in `tools/theme_tokens_checks.mjs:37,41`. Risk M.
- **Undefined custom property used:** `--depth` (set per row in `file-rows.js:21`, read in `file-editor.css:24`). Not a bug.
- **Keyframes: all 6 used** (`message-in`, `menu-pop`, `dialog-in`, `toast-in` in `chat-shell.css:45-64`;
  `skill-sheet-in` in `skills-ui.css:44-46`; `file-viewer-in` in `work.css:84-85`).
- **Fonts:** `bricolage.ttf` used by `@font-face` in `palette.css:1`; `bricolage-OFL.txt` is linked from `license-notices.js:15`.
- **Dangling `#id` selectors: 0.** The only `#hex` hits are colour values in `palette.css`.
- **Duplicated token block:** D-14.
- Existing duplicate-selector findings are in `docs/design-audit.md` (F12); not repeated here.

## 6. Exports and obsolete compatibility paths

Export analysis: 483 export names across 165 modules; 84 have no named or namespace importer in `web/`. After counting
re-exports and the `views[current]` dynamic lookup in `app.js:65`, 78 remain, classified as follows.

- **Live through re-export or dynamic lookup (keep):** `views.js` `chat`, `node`, `models`, `profile`, `admin`, `skills`
  (`app.js:65`); `workspace-pages.js` `node`, `models`, `profile`; `administration.js` `markup`; `skills-library.js` `markup`;
  `attachment-view.js` `render` (re-exported by `chat-attachments.js:6`, used by `message-renderer.js:7`).
- **Dead (D-01):** `chat-kind.js` `KINDS`.
- **Product-dead, test-only consumers:** `model-hub-session.js:6` `forgetVariants` (D-02, `tools/hub_estimate_checks.mjs:58`);
  `sandbox-languages.js:41` `forgetSandboxLanguages` (D-03, `file_viewer_checks.mjs:125,131`, `sandbox_languages_checks.mjs`);
  `api.js:7` `remembered` (D-04, `remembered_access_checks.mjs`). Verify whether sign-out should reset these caches
  (`forgetSandboxLanguages` in particular: if sign-out does not clear the sandbox language cache, that is a bug to fix, not dead code).
- **Internal use only (N-02 to N-06):** `chat.js` `beginImage`, `replaceImage`, `paint`; `work-layout.js` `button`;
  `image-run.js` `POLL_MILLIS`; `chat-kind.js` `FILTERS`.
- **Named test-only imports (44 names, N-07):** for example `admin-keys.js` `statusLabels`, `code-keys.js` `INDENT`,
  `api.js` `RequestError`, `theme-sync.js` `normalizeTheme`, `waiting-model.js` `LOADING_NOTICE`, `model-threads.js` `describe`.
  Each needs a test edit before the `export` is removed. Keep the export by default.
- **Re-export hop (N-07a):** `message-renderer.js:2` `splitReasoning`, consumed by `chat-context.js:2`.

Obsolete compatibility candidates:

- **C-01 (verify, M): `LEGACY_BOUND` fallback.** `conversation-session.js:10-11` and `:75` default the server-bound argument
  names to `['project','chat','baseSha']` when a tool payload has no `bound` field, with the comment "Servers older than the bound list
  omit it". The server now always sends `bound` (`gateway/.../ToolRun.kt:33`). The web assets are served by the same APK's node
  with `Cache-Control: no-store` (`WebAssets.kt` `securityHeaders`), so client and server cannot be two versions apart.
  Before removing: check that no other producer of tool payloads exists (`grep -rn '"bound"'`) and that `work_session_checks.mjs`,
  `project_tool_checks.mjs` do not rely on the fallback.
- **Kept (persisted data, not servers):** `chat-kind.js:6` `kindOf` ("older responses" are stored chats without a kind);
  `message-time.js` (missing legacy timestamps); `code-run-card.js:9` and `work-run.js:5` (stored results without stdout/stderr split);
  `chat-follow.js:13` (stored messages without a per-turn decision); `visual-id.js:1` (legacy booleans in model output);
  `chat-archive.js:15` `/migrate` and `PagedChatRoutes.kt` legacy single-record path (single-record chats still exist until their first save; see `docs/history-body.md`).
- **Kept (live producer):** `admin-keys.js:4` and `:19` `RESERVED` ("Legacy phone key") is produced by `core/.../KeyStatus.kt:12`.
- **No compatibility shim found:** storage keys. `remembered-access.js` reads only `nodellm-client-access-v1` with `version:1`; no older key is migrated.
- **Wording only:** `theme-sync.js:4` "Legacy browser values" describes validation (`normalizeTheme`), not a migration.

## 7. Tests that only exercise dead or obsolete behaviour

- **T-01** `tools/hub_estimate_checks.mjs:58` calls `session.forgetVariants()`. Delete with D-02 only after deciding whether the hub session must reset on sign-out.
- **T-02** `tools/sandbox_languages_checks.mjs` (lines 34-57) and `tools/file_viewer_checks.mjs` (125, 131) use `forgetSandboxLanguages()` as a cache-reset seam. Keep until sign-out behaviour is decided (D-03).
- **T-03** `tools/remembered_access_checks.mjs` uses `api.remembered`, which has no product caller (D-04). Verify before removing the export; the test may be the only proof of a session-state invariant.
- **T-04** `tools/theme_tokens_checks.mjs:37,41` and `tools/theme_palette_lib.mjs:8` require `lime-soft`, `avatar`, `avatar-bg`. These tokens have no UI use. Removing them changes the contrast contract. `docs/design-audit.md` says every theme must define the same token set.
- **T-05** `tools/admin_keys_checks.mjs:11,33` asserts every `statusLabels` value. Not dead (RESERVED is live); keep the test.

No test covers the `LEGACY_BOUND` fallback directly (verify with the grep in C-01).

## 8. Summary of dead-code candidates by safety

| Group | Items | Needs test edit | Needs route change |
|---|---|---|---|
| Safe now (section 3, items 1-10) | D-01, D-08, N-02 to N-06, D-12, D-03, N-07a | no | no |
| Test edit needed | D-02, D-03, D-04, T-04 tokens (D-05 style) | yes | no |
| Behaviour decision needed | C-01, D-03 sign-out reset, D-09 label conflict | maybe | no |
| Module merge or move | thin single-importer modules (listed below) | yes | yes (WebAssets.kt) |

Thin modules (10 lines or fewer, one importer), candidates for merging into their importer (low value, verify each):
`chat-exchange.js` (9, `chat-history.js`), `chat-list-scope.js` (6, `history-drawer.js`), `chat-project-binding.js` (6, `chat-history.js`),
`conversation-output.js` (9, `chat-follow.js`), `deadline.js` (6, `admin-state.js`), `model-hub-session.js` (6, `models-page.js`),
`request-state.js` (3, five importers), `visual-id.js` (5, `message-diagram.js`), `waiting-model.js` (9, `chat-follow.js`).
Merging removes a route each; `asset_import_checks.mjs` and `web_asset_serving_checks.py` enforce the route table.

## 9. Reproduction

Run from the repo root. Scripts are not kept in the repo; these commands reproduce the evidence.

- Route and orphan check: `.tools/node/bin/node tools/asset_import_checks.mjs`
- Export consumers (named or namespace imports, `window.` uses): grep `import\s*\{[^}]*NAME` across `web/` and `tools/`; for dynamic test imports grep `const \{[^}]*\} = await import(.*web/`.
- Word-level test mention: `grep -rln "\bNAME\b" tools`. Common words (`render`, `use`, `paint`, `button`) produce false positives; confirm by reading the test.
- Dynamic class names: `grep -n 'class.*\${' web/*.js` and `grep -n "className = \`" web/*.js`.
- Custom properties: `grep -o -- '--[a-z-]*' web/*.css | sort | uniq -c`; uses: `grep -rn "var(--NAME" web`.
- DOM ids: list `id="..."` in `web/index.html` and `web/*.js`, plus `.id = '...'` assignments; then grep each id as `#id`, as a quoted string, and in `tools/`. An id with no hit is a candidate (section 3, item 2).
- Duplicate helpers: `grep -n "const element\|const node\|function element" web/*.js`, `grep -n "toLocaleString" web/*.js`, `grep -n "setTimeout(refresh" web/*.js`.

## 10. Uncertainties and limits

- Regex-based analysis, no AST: a symbol shadowed by a same-named local can be undercounted (a missed dead item, not a false dead item).
  Every "zero consumers" claim was checked with a second grep; claims that could not be confirmed are marked verify.
- WIP files (section header) may change before anyone acts on them.
- Tests were not run for this audit. Only `tools/asset_import_checks.mjs` was executed (passes). Every rerun list above is a recommendation, not a result.
- No device, ADB, or phone check was made; nothing here affects on-device behaviour until the listed tests and a phone run are done.
- The two `label` conflicts (D-09) and the `file-rows.js` KB label (D-02) are visible to users; they are findings, not cleanup, and need a product decision.
- Design-audit findings (F12 duplicate selectors, token contrast) are not repeated.

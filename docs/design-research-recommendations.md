# NodeLLM UI/UX design research: recommendations by screen

Parent: [design-research.md](design-research.md). Findings: [part 1](design-research-findings-a.md), [part 2](design-research-findings-b.md).

## 3. Recommendations mapped to NodeLLM screens

Effort: S (under a day), M (days), L (a week or more). Risk: the chance the change
breaks behaviour or a verified contract. Each item is testable as written.

### 3.1 Global (all screens)

**R1. Create a named type, radius, shadow and spacing scale in the token files.**
Replace literal values in `web/*.css` with named steps; forbid new literals with
a checker like `tools/theme_tokens_checks.mjs`.
- Rationale: 17 font sizes and 12+ radii show drift (section 2.10).
- Test: a script fails if a CSS file introduces a `font-size` not in the scale; a
  visual diff of all five pages in light and dark shows no unintended change
  beyond the intended steps.
- Effort: M. Risk: medium (visual regressions across pages). Map to the existing
  36-token theme system.

**R2. Set one touch-target standard: 48 px for primary and icon buttons, 44 px
minimum for dense lists, never below 24 px.**
- Rationale: Android 48 dp guidance; WCAG 2.5.8 floor; repo uses both 44 and 48.
- Test: a DOM check on the WebView lists interactive elements below 44 px and
  fails on any below 24 px; manual check of composer, nav and drawer on the phone.
- Effort: S. Risk: low; may enlarge some dense rows (check Status and history).

**R3. Enforce WCAG 1.4.11 for controls and focus in every theme.**
Extend `tools/theme_tokens_checks.mjs` to check: selected/focused control colours
and focus ring against adjacent surfaces at 3:1; focus ring uses two colours
9:1 apart or a 3:1-compliant single colour.
- Test: the check passes for all eight themes; failing values are listed by token
  name.
- Effort: S. Risk: low; may require raising `line` or focus tokens in some
  themes (Sand, Ocean, Light).

**R4. Use `prefers-reduced-motion` for every non-essential motion.**
Audit the four existing occurrences; cover drawer, expanding panels, progress
shimmer, typewriter text and blinking cursor (Smashing; MDN).
- Test: with reduced motion on (emulated in the WebView or browser), no
  animation longer than 100 ms runs and the drawer still opens.
- Effort: S. Risk: low.

**R5. Keep one visible focus style and make focus not obscured.**
Ensure sticky composer, top bar and image dock never fully cover the focused
element (WCAG 2.4.11), e.g. by scrolling focused elements into view with
`scroll-margin` equal to the sticky height.
- Test: keyboard tab order through each screen with a 2-line composer open; the
  focused control stays visible.
- Effort: S. Risk: low.

**R6. Make the 0.1 s / 1 s / 10 s feedback contract explicit in code comments and
in a checklist for each long action.**
Actions over about 1 s show a working state; over about 10 s show percent or
stage, elapsed time and cancel/pause (NN/g).
- Test: unit or WebView check that a simulated 12 s task shows progress and a
  cancel control within 1 s.
- Effort: S. Risk: low.

### 3.2 Chat screen

**R7. Protect the reading position while streaming.**
Auto-follow only when the user is within a small threshold of the bottom; stop
following when the user scrolls up; resume at bottom; reset per new stream
(Smashing; NN/g). Append to live nodes; batch chunks per animation frame.
- Test: scripted stream of 2,000 tokens while the user scrolls up at token 300;
  the scroll position does not change after the user's scroll; no layout jump
  greater than one line in a frame sample.
- Effort: M. Risk: medium; touches the hot path. Check `web/chat-follow.js`.

**R8. Stop and partial output.**
When the user stops, keep the partial text and offer Continue and Regenerate
(secondary sources; matches `chat-continue.js` concept). The stop control is in
the same position as send so the composer does not change width.
- Test: stop at token 50; text remains; Continue appends; composer does not jump.
- Effort: S-M. Risk: low.

**R9. Thinking: explicit state, collapsed summary, never the answer.**
Show "Thinking" with elapsed time while reasoning; collapse to a one-line summary
("Reasoned for 12 s - Show") when finished; never replace the answer; ensure the
reasoning boundary is owned by the app's parser, not model text (open-webui
lessons).
- Test: with a model that emits reasoning and one that emits none, the answer is
  visible and identical in both; reasoning is hidden by default; the indicator
  appears within 1 s of the first reasoning token or the start of the request.
- Effort: S. Risk: low; check existing `chat-reasoning-scroll.md` contract first.

**R10. "+" menu grouped by purpose, with a status line for each toggle.**
Group Thinking effort and Approvals first (settings), then capabilities (Web, Deep
research, Code, Images, MCP) and Skills as a separate section; each item shows
its real availability ("Not available: no search key") rather than hiding.
- Rationale: matches project instructions file and the "+" design in `docs/design.md`; avoids
  invisible capabilities.
- Test: each item in each policy state (allowed, denied by node, unavailable on
  client) shows the right label; no item is enabled that the node denies.
- Effort: S-M. Risk: low.

**R11. Message long-press menu with visible equivalents for keyboard users.**
Keep long-press (project instructions file) and add a focusable "more actions" control reachable
by keyboard and by screen reader; the same actions in both.
- Test: every action reachable by Tab and by a screen-reader rotor; long-press and
  keyboard produce identical menu items.
- Effort: S. Risk: low. Note the repo's rule against three-dot menus is about
  visual design; an accessible equivalent that is not visible on touch needs a
  decision (open question Q5).

**R12. Code, LaTeX and structured content are visually distinct blocks.**
Code blocks show language and Copy; LaTeX source in its own code block; prose
stays in the body typeface; no execution and no text change (project instructions file).
- Test: a fixture with prose, code, formula and JSON renders each with its own
  style in both themes; copy returns exact source text.
- Effort: S. Risk: low.

**R13. Empty chat as an invitation.**
Three suggested prompts as buttons (not text), a one-line scope statement that
names the current model and whether web/code are available.
- Test: no suggestions when the node is offline; state line names the real model.
- Effort: S. Risk: low.

**R14. Errors with cause, consequence and remedy.**
Example: "Reply stopped: the node ran out of memory for this context. Your message
is saved. Lower the context in Models, then Retry." Use one error component.
- Test: each error code in the API maps to one message; no raw exception text.
- Effort: S-M. Risk: low.

### 3.3 Work screen (projects, code)

**R15. Keep Work's primary task in view: conversation first, files in a dedicated
view.**
On phones, file tree and editor open as sheets or a separate view; on wide
screens, tree left and editor right (`docs/design.md` plan).
- Test: at 360 px width, no horizontal scroll; tree and editor never both
  full-width at once; the composer remains reachable with the keyboard open.
- Effort: M. Risk: medium (layout across breakpoints).

**R16. Tool-call cards for code runs and file edits.**
Each card shows the tool name, a short argument summary, status (running,
succeeded, failed, denied by policy), and expands to the full input and output.
- Test: a denied call shows "Denied by node policy", not a generic failure.
- Effort: M. Risk: low to medium; ties to `docs/tool-cards.md`.

**R17. Make policy visible before a tool runs.**
Show the approval mode and what it allows (read files, write files, run code)
next to Work's composer, not only in settings.
- Test: a run request in the "ask" mode shows an approval card; the card cannot be
  dismissed silently.
- Effort: M. Risk: medium; security-relevant. Must follow the node's policy, not
  the client's.

**R18. Project memory file is visible and editable.**
Show the project's `project instructions file` (when recognised) as a read-only context source
with an Edit action; do not grant permissions from it (project instructions file).
- Test: content of recognised files appears in the "context used" list; toggling
  it does not change permissions.
- Effort: S. Risk: low.

### 3.4 Status screen (node and resources)

**R19. Glance first, detail on demand.**
Top: state (online, busy, queue length, master-only figures), then resource
summary tiles with units and timestamps; details (per-core CPU, sensors, request
list) in expandable sections (`docs/status-hardware.md`).
- Test: on 360 px width the summary fits above the fold; each sensor shows a
  reading or "not available on this device"; no invented thresholds.
- Effort: M. Risk: low.

**R20. Queue as an ordered list with priority, owner and age.**
Master requests are always first (project instructions file); show a "Master" marker and the
policy reason for each lower position.
- Test: a fixture with mixed priorities shows the master first and the reason
  text for each waiting client.
- Effort: S-M. Risk: low.

### 3.5 Models screen

**R21. Three-state RAM verdict with its basis.**
Positive (fits, with estimate components), negative (does not fit, amount short),
unknown (metadata insufficient). Show components (weights, KV cache, context,
runtime margin) on expand (`docs/automatic-limits.md`).
- Test: fixture with a small, a large and a metadata-missing model yields the
  three labels; text and icon differ, not only colour.
- Effort: S-M. Risk: medium (must match the planner in code).

**R22. Download card with explicit states.**
Show downloading, paused, resuming, verifying, installed, failed; percent and bytes
computed from bytes on disk after resume (Hugging Face forum issue); verified
digest or size shown after verification.
- Test: kill and resume at 40 %; the progress bar starts at the on-disk byte count,
  not zero; a corrupted file moves to "failed" with a Retry action.
- Effort: M. Risk: medium; file integrity must not regress.

**R23. Context slider with the real maximum and the streaming consequence.**
Slider from 0 to the model's maximum context (`project instructions file` 8 December); label the
value in tokens and show, at the Load action, what stays in RAM and what streams
(measured where the device allows, otherwise estimated and labelled).
- Test: moving the slider updates the estimate; Load shows the same split as the
  planner.
- Effort: M. Risk: medium.

**R24. Library uses sorting and filters with a visible "active" model.**
Active model first; filters by kind (text, image) already exist (commit e32a974);
add a count of results in the list heading.
- Test: filter counts equal list length; active model is always first.
- Effort: S. Risk: low.

### 3.6 Administration screen (master only)

**R25. Keys as a table on wide screens, cards with an overflow menu on phones.**
Each key shows name, priority, budget, created, expires and state (active,
expired, revoked). Revoke and delete require a confirmation that names the key.
- Test: revoke requires confirmation; the confirmation text includes the key name;
  revoked state is visible without opening details.
- Effort: M. Risk: low.

**R26. Administration explains master-only controls.**
Clients never see this tab (see Q3). For the master, each setting shows its
effect in one line ("Applies to new requests") and the restart requirement, if
any.
- Test: every setting that needs a restart says so.
- Effort: S. Risk: low.

### 3.7 Profile screen

**R27. Profile keeps identity, preferences and data controls in separate groups.**
Groups: General (theme, language note), Personalisation, Data controls, Account;
usage calendar as a single chart with a table alternative (existing activity
plan).
- Test: a screen reader user can read the usage data as a table; the theme picker
  announces the change once.
- Effort: S. Risk: low.

**R28. Theme picker with live previews and a system option.**
Already present in `docs/design.md`; add a one-line note for each theme on what
it is for (contrast, warmth) and keep the eight-theme set.
- Test: previews use the theme tokens; the High contrast option meets 7:1.
- Effort: S. Risk: low.

### 3.8 Image dock and image generation

**R29. Dock states: idle, queued, running (with stage and elapsed time), done,
failed.**
Use determinate progress when the node reports steps; otherwise an indeterminate
bar with elapsed time and a cancel action (NN/g 10 s rule).
- Test: a 15 s job shows elapsed time and cancel; a failed job shows the reason
  and Retry.
- Effort: S-M. Risk: low.

**R30. Parameters before generation, reuse after.**
Presets above the prompt; "Reuse settings" on a finished image; variations are new
items linked to their source.
- Test: reuse restores all parameters; variation keeps the parent link.
- Effort: M. Risk: low.

### 3.9 Navigation shell (all screens)

**R31. Five labelled destinations in fixed order.**
Chat, Status, Models, Administration, Profile; labels always visible; active state
marked by colour and shape/weight (not colour only) (Material; Apple).
- Test: labels present at 320 px; active destination has a non-colour indicator;
  order identical for master and client.
- Effort: S. Risk: low.

**R32. Keep the navigation visible when a sheet or drawer opens, except where a
modal needs full attention.**
Apple's guidance on visibility applies; the existing `keyboard-open` rule that
hides navigation while typing is acceptable as a documented exception.
- Test: opening the history drawer keeps the bar visible; with the keyboard open,
  the bar hides and returns on blur.
- Effort: S. Risk: low.


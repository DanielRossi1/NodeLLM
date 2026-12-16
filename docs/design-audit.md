# NodeLLM UI/UX audit (current web and Android WebView UI)

Status: analysis only. No source, test or device state was changed. This file is the only artifact written.

## 1. Scope, method and limits

- Screenshots read: `build/screens-20261213T110924Z/` (02 Status, 05 drawer mid-transition, 06 image dock, 08 Administration, 09 Profile), and `docs/images/` (composer-tools.png, models-context-slider.png, chat-answer.png). Not read: 01, 03, 04, 07 and `docs/images/status-resources.png`.
- Code read: `web/index.html`, `web/styles.css`, `web/palette.css`, `web/themes.css`, `web/ui-spacing.css`, `web/chat-shell.css`, `web/models.css`, `web/work.css`, `web/workspace.css`, `web/skills-ui.css`, `web/tool-cards.css`, `web/status-hardware.css`, `web/activity.css`, `web/theme.js`, `web/navigation-icons.js`, `web/views.js`, `web/app.js`, `web/status-page.js`, `web/status-hardware.js`, `web/models-page.js`, `web/model-library.js`, `web/administration.js`, `web/admin-pages.js`, `web/personal-settings.js`, `web/workspace-pages.js`, `web/image-chat.js`, `web/tool-controls.js`, `web/chat.js`, `web/message-hold.js`, `web/history-drawer.js`, `web/model-context.js` (one line only). Rules: `project instructions file` (Interfaccia section), `docs/design.md`, `the local design skill file (not published)`.
- Contrast: computed from the token values in `palette.css` and `themes.css` with the WCAG 2.x relative-luminance formula (script in the session scratchpad, not in the repo). Surfaces are the solid tokens only; `color-mix()` tints, opacity and gradients were not computed.
- Duplicate selectors: counted by parsing all `web/*.css` rules (comments and media wrappers stripped).
- Not verified: no live browser, no phone (ADB not used, per instructions), no screen reader, no rendering at desktop widths, no reduced-motion or keyboard run, no performance profile. Findings marked "unverified" come from reading code only.

## 2. Ranked findings

Severity: High = blocks a core task or breaks a stated requirement; Medium = degrades clarity, consistency or maintainability; Low = polish or risk to verify.
Effort: S = under 1 hour, M = half a day to a day, L = multi-day.

### F1. High. Chat (image dock). Prompt field is the narrowest control; seven settings open by default
- Evidence: `build/screens-20261213T110924Z/06-drawer-settled.png` shows "Describe the image…" at about one third of the width, next to Options and Generate image. Above it, the options panel is open: negative prompt, size, sampler, steps slider, CFG slider, seed and Random seed. `web/chat-shell.css:75` (`.image-bar textarea{flex:1;width:auto;min-width:0}`) lets the buttons take the space. `web/image-chat.js` sets `panel.hidden = false` at creation and again in `apply()`, so the panel reopens for every model.
- Why it matters: the prompt is the primary input but gets the least space. Open-by-default settings push the prompt down and break progressive disclosure. The CSS comment calls the open panel deliberate, so the open default is a product decision to revisit; the narrow textarea is a layout bug either way.
- Fix: put the textarea on its own full-width row, with Generate and Options on a row below. Keep the panel collapsed by default, with a one-line summary ("512 × 512 · 20 steps · Euler a") next to Options. Keep the summary and the Stop/Vary states.
- Effort: S. Files: `web/chat-shell.css` (lines 70-90), `web/image-chat.js`.

### F2. High. All themes except High contrast. Control borders below 3:1
- Evidence (contrast of `--line` against `--panel`, computed): Light 1.40, Dark 1.78, Midnight 2.01, Forest 2.03, Sand 1.60, Ocean 1.50, High contrast 5.33. Inputs, selects, the segmented control outline, checkboxes and the composer border all use `--line` (the input rule in `web/styles.css`, and `.composer` in `web/chat-shell.css`). `web/palette.css` and `web/themes.css` define `--line` per theme.
- Why it matters: WCAG 1.4.11 needs 3:1 for the visual boundary that identifies a control. Fields and checkboxes are hard to see in every theme except High contrast. The text tokens pass (see section 4).
- Fix: add `--control-line` (3:1 against `--panel` and `--bg`) for controls and keep `--line` for decorative dividers. Candidate values to validate with the same formula: Light `#7d918b` (3.28 on panel), Dark `#5f7a7b` (3.23), Midnight `#5a6f9e` (3.63), Ocean `#5f9097` (3.45), Sand `#8c7a60` (3.99). Recheck against `--bg` and `--soft` too.
- Effort: S. Files: `web/palette.css`, `web/themes.css`, `web/styles.css`, `web/chat-shell.css`.

### F3. High. Models and context copy uses engineering terms without explanation
- Evidence: `docs/images/models-context-slider.png` shows "Estimate: KV F16 461 MiB · compute buffer 353 MiB · RAM budget 2.62 GiB · answer up to 16,384 tokens" (generated at `web/model-context.js:40`). The pill reads "Context 32K · All in RAM". The row shows "Q4_K_M", "GGUF metadata", and "Vision: No projector associated".
- Why it matters: AGENTS requires RAM estimates a person can understand. The master cannot tell what KV, compute buffer or RAM budget mean, or whether the numbers add up. The 32K pill and the 32,768 tokens value say the same thing twice.
- Fix: write a plain breakdown: "Model 1.19 GiB · conversation memory 461 MiB · working memory 353 MiB · free margin 2.62 GiB · longest reply 16,384 tokens". Put the technical names in the info sheet. Keep the context value in one place (pill or slider label, not both). Use one sentence for the placement ("All in RAM" or "Streams 300 MiB of weights").
- Effort: M. Files: `web/model-context.js`, `web/model-memory.js`, `web/models.css` (`.model-context-*`), `web/model-library.js`.

### F4. High. Status. Hierarchy and wording mislead; sensor reasons only in tooltips
- Evidence: `build/screens-20261213T110924Z/02-chat-page.png` (this file is the Status page, the name is wrong; see F22). The battery card's large figure is the temperature ("29.2 °C"), and the heading "Battery" sits to its left in a 144 px box. The CPU section has eight saturated blue core tiles and the line "Threads: decode not loaded · prompt not loaded · clusters: 4 × 2.40 GHz + 4 × 1.80 GHz" (`web/status-hardware.js`, `threads()`). Sensor reasons and sources exist only in `title` attributes (`web/status-hardware.js`, `row.title = sensor.reason`, and the CPU temperature line), so touch and keyboard users cannot read them. The "Clock not exposed" label is generated in the same file.
- Why it matters: AGENTS asks for real states and clear sensors. A reader sees temperature before charge, and a cluster description where a plain answer is needed. The reasons for unavailable sensors are not reachable on touch or with a keyboard.
- Fix: give each card one primary value and one caption ("Battery: 100% · 29.2 °C"). Move threads and clusters into the "Details" disclosure. Show sensor reasons as visible text under the row, not as a tooltip. Use a single accent for core tiles, with an intensity from the clock value only if the scale is labelled.
- Effort: M. Files: `web/status-hardware.js`, `web/status-hardware.css`, `web/status-page.js`.

### F5. Medium. Models. Dense per-model stack and several signals for one state
- Evidence: `docs/images/models-context-slider.png`. One loaded model shows: "Loaded" chip, "Already loaded" text under the name, a "Reload" button, a chevron, four equal disclosure rows (Model preset, Memory estimate, Source and model details, Vision), a context pill with a chevron, a slider, a 32 px info button and two explanation lines. The top card repeats the loaded model name (`web/models-page.js`, "Loaded model"). An insufficient-fit row is shown only by a 3 px muted bar and a `--soft` background (`web/models.css`, `[data-fit=INSUFFICIENT]`).
- Why it matters: AGENTS asks for essential information and quick actions visible at once, with the rest expandable. A loaded model shows its state four times. The insufficient state is hard to see (a 3 px muted bar).
- Fix: one state label per row ("Loaded"). Remove "Already loaded" and the duplicate summary. Group preset, memory and source under one "Details" disclosure. Show the insufficient state as text ("Does not fit in RAM") next to the Load button.
- Effort: M. Files: `web/model-library.js`, `web/models-page.js`, `web/models.css`.

### F6. Medium. Chat composer (+ menu). Three row styles and hidden on/off state
- Evidence: `docs/images/composer-tools.png`. "Attach document" is a soft block, "Skills 9 of 9 on" is a bordered soft button, and Web search, Deep research and Code execution are plain rows. Pressed state is shown only by a ✓ added through CSS (`web/chat-shell.css`, `.chat-tool-options button[aria-pressed=true]::after`). The Approvals value "Auto-approve allowed actions" sits on the same line as its label and is long for a 370 px menu. Disabled items use `opacity .5` (global `button:disabled`).
- Why it matters: the same kind of control (a toggle) looks like three different things. On/off state depends on a glyph. Long values compete with labels.
- Fix: one row component: icon, title, one-line description, and a visible switch or check. Use the same component for Attach, Skills, the tools and the sliders. Put long option names in the description line.
- Effort: M. Files: `web/tool-controls.js` (markup), `web/chat-shell.css` (`.composer-menu`, `.chat-tool-options`), `web/skills-ui.css` (`.skill-toggle`).

### F7. Medium. Header and Profile. Two theme controls, and the header button has contradictory accessibility state
- Evidence: `web/index.html:12` adds a moon button in the header. `web/theme.js` (`sync`) sets its `aria-label` to "Use light theme" or "Use dark theme" and also sets `aria-pressed`. The Profile page has the full picker (`web/personal-settings.js`, Appearance). Screenshots 02, 08 and 09 all show the moon in the header.
- Why it matters: a toggle whose label changes and which also reports `aria-pressed` gives contradictory state to a screen reader. The header button duplicates the Profile setting.
- Fix: keep one quick toggle, with a stable label ("Dark theme") and `aria-pressed` alone. Or remove it from the header and keep Profile only. Decide and document in `docs/design.md`.
- Effort: S. Files: `web/theme.js`, `web/index.html`.

### F8. Medium. Profile. Tab-like buttons duplicate the page title; dense theme grid
- Evidence: `build/screens-20261213T110924Z/09-profile.png`. A 2×2 grid of buttons (General, Personalization, Data controls, Account) looks like tabs but uses the same style as plain buttons (`web/workspace.css` `.preferences-nav`, which is a sidebar on wide screens). The selected "General" button is followed by an H2 "General", and then an H3 "Appearance" with a large gap (about 60 px) above it. The eight theme cards are two columns tall, so Appearance fills the first screen.
- Why it matters: AGENTS asks for no duplicated information. The title says the same as the active button. The gap breaks the rhythm.
- Fix: use a real tab list (role tablist) with the same style as the segmented controls, and remove the H2 that repeats the tab. Make the theme grid three columns at 650 px or more, or two compact rows. Reduce the gap above section headings to one token.
- Effort: S. Files: `web/personal-settings.js`, `web/workspace.css`, `web/ui-spacing.css`.

### F9. Medium. Icon system. Text glyphs next to SVG icons
- Evidence: header hamburger "☰" (`web/index.html:11`), composer "＋" and send "↑" (`web/views.js`, chat markup), stop "■", close "×", "↓" jump button, and "↓" in the project list. The navigation icons (`web/navigation-icons.js`) and the theme icon (`web/index.html:12`) are SVG at 24 px with stroke 1.8. In `docs/images/composer-tools.png` the send arrow is a thin text glyph whose size depends on the font.
- Why it matters: AGENTS asks for recognisable, consistent icons. Text glyphs vary in weight and size across platforms and make the header and composer look unfinished next to the nav.
- Fix: add the composer and header icons to the same SVG module (plus, arrow up, stop square, close, menu, arrow down). Keep the glyphs as fallback only.
- Effort: S-M. Files: `web/navigation-icons.js` (extend or add `web/icons.js`), `web/index.html`, `web/views.js`, `web/chat.js`.

### F10. Medium. Typography. No scale: 17 font sizes, and 11 px text for nav labels and timestamps
- Evidence (count of `font-size` declarations across `web/*.css`): 13px ×38, 12px ×28, 14px ×12, 11px ×8, 15px ×5, 16px ×4, 17px ×5, 20px ×7, 22px ×4, 24px ×4, 26px ×3, 30px, 25px, 23px, 21px, 19px, 18px, plus `clamp()`, `rem` and `em` values. Nav labels are 11px (`web/styles.css` line 21, `.main-nav button`). Timestamps are 11px (`web/chat-shell.css`, `.message-time`). Headings use 20, 22, 24, 26 and 30 px depending on the page (`web/styles.css` line 6, `web/work.css`).
- Why it matters: small text on a phone is hard to read, and the lack of steps makes hierarchy depend on local choices.
- Fix: six steps (see section 4). Nav labels and timestamps at 12 px minimum.
- Effort: M (replacement of values, visual check per page). Files: all `web/*.css`.

### F11. Medium. Touch targets under 44 px in several controls
- Evidence: `web/chat-shell.css:52` sets `.message-time>summary{min-height:0;padding:1px 2px}`, so the timestamp disclosure is about 16 px tall. `web/models.css:39` sets `.model-context-info{width:32px;height:32px;min-height:32px}`. Checkboxes are 20 px (`input[type=checkbox]` in `web/workspace.css`) and `.preset-automatic input` is 20 px (`web/models.css`), acceptable only where the whole label is the target. The global rule sets 44 px (`web/styles.css` line 13), so these are explicit overrides.
- Why it matters: AGENTS and `docs/design.md` promise 44 px commands. Fine targets are hard to hit in a moving chat.
- Fix: keep the timestamp readable but make the whole message row the tap target, or give the summary 44 px height with the time right-aligned. Set `.model-context-info` to 44 px. Make checkbox rows full-width labels.
- Effort: S. Files: `web/chat-shell.css`, `web/models.css`, `web/styles.css`.

### F12. Medium. CSS maintainability. Duplicate and conflicting rules; minified blocks
- Evidence: 105 selectors are defined in more than one rule across `web/*.css`. Examples: `.message.tool` in `web/chat-shell.css:50` (monospace, 13 px, bordered) and `web/tool-cards.css:1` (inherit, 14 px, no border); `.message.user` defined twice and `.message.assistant` three times in `web/chat-shell.css`; `.download-progress` in `web/models.css:29` (accent border) overridden by `web/workspace.css` (line border); `:root` and `.app-header` in `web/palette.css` and `web/ui-spacing.css`; `.fingerprint` twice in `web/workspace.css`. Several files are a few very long lines (`web/styles.css`, `web/chat-shell.css`, `web/models.css`).
- Why it matters: the result of a rule depends on load order, and reviews of single long lines cannot catch regressions. This is the main cause of "it looks different on this page" bugs.
- Fix: one owner per component (for example, all message bubble rules in one file). Delete overridden rules. Reformat to one rule per line before refactoring. Add a small check script (no new dependency) that fails on duplicate selectors with different declarations.
- Effort: M. Files: `web/chat-shell.css`, `web/tool-cards.css`, `web/models.css`, `web/workspace.css`, `web/styles.css`, `web/palette.css`, `web/ui-spacing.css`.

### F13. Medium. Tokens. Radii, breakpoints and min-heights are magic numbers
- Evidence: about 20 distinct `border-radius` values (3, 4, 6, 7, 8, 9, 10, 12, 14, 16, 18, 20, 22, 24, 999, 50%, and rem values such as `.6rem`), used across components with no naming. Breakpoints are 350, 400, 420, 650, 850, 900 and 1024 px. Minimum heights include 31 uses of 44 px and single uses of 36, 40, 48, 52, 60, 68, 80 and 160 px. `web/ui-spacing.css` defines `--space-1` to `--space-5` but only a few rules use them.
- Why it matters: AGENTS asks for tokens and no magic numbers. The variety makes it hard to keep components consistent across the five pages.
- Fix: see section 4 (radius, space, breakpoint and motion tokens).
- Effort: M. Files: all `web/*.css`.

### F14. Medium. Administration. Connection card outweighs the empty client list
- Evidence: `build/screens-20261213T110924Z/08-administration.png`. "Client keys · No registered keys." has one primary button. Below it, the "Connect a device" card takes most of the first screen, with a 240 px white QR block on a dark surface (`web/connect-device.js`, `web/admin-pages.js`). The address `https://<LAN address>:8080` is shown here and also in the Status page "Service and server" list (`web/status-page.js`, `server-details`).
- Why it matters: the first task on this page is creating or finding a key. A bright QR block on dark theme pulls the eye away. The address is duplicated across two pages.
- Fix: move "Connect a device" behind a "Connect a device" button that opens a sheet, or put it after the key list. Use a neutral QR frame in dark themes. Keep the address on one page only, linked from the other.
- Effort: S-M. Files: `web/admin-pages.js`, `web/connect-device.js`, `web/status-page.js`, `web/workspace-pages.js`.

### F15. Medium. Desktop LAN browser. Navigation is hidden and layout only stretches
- Evidence: the bottom nav is hidden outside the native app (`web/styles.css` line 21, `body[data-native="false"] .main-nav{display:none}`), and `allowed()` in `web/app.js` removes Status, Administration and Models for browser sessions. On desktop, the only navigation is the history drawer and its footer (Profile, Skills). `#content` is capped at 1120 px (`web/styles.css` line 20). Chat is 900 px, with the composer at 780 px. The only desktop-specific layout found is the drawer pinning at 1024 px.
- Why it matters: LAN clients on desktop browsers have no visible map of the app, and the content is a single centred column that would look empty on wide screens. Layouts were not rendered at 1280 or 1920 px, so this is unverified.
- Fix: a left rail on width 900 px and up (Chat, Profile, and Models or Status for clients where policy allows), with the same icons as F9. Cap reading width at 760 px and let tables and status grids use the full width.
- Effort: M-L. Files: `web/styles.css`, `web/app.js`, `web/chat-shell.css`, `web/workspace.css`.

### F16. Medium. Accessibility. Live region around the whole conversation
- Evidence: `web/views.js` chat markup puts `aria-live="polite"` on `#messages`. The region contains the whole conversation and, during a streamed reply, the text of each update. `web/chat.js:92` handles Enter and IME correctly (`isComposing` is checked), which is good.
- Why it matters: screen readers may announce large or repeated text during streaming. The status regions elsewhere (`role=status` on `#chat-loading`, the notes) are the right place for short state.
- Fix: keep the messages list without `aria-live`. Announce completion ("Reply complete") and errors through the existing `role=status` element.
- Effort: S. Verification needed with a screen reader (unverified). Files: `web/views.js`, `web/chat.js`.

### F17. Low. Chat answer. Reasoning and timing disclosures inside the bubble
- Evidence: `docs/images/chat-answer.png` shows "Reasoning" with a left accent bar, then "Timings (phone)" as a disclosure in body text, then the answer. Both use the same weight as the answer.
- Why it matters: the timing line reads like part of the reply. Reasoning and timings are secondary.
- Fix: make both secondary (smaller, muted, collapsed by default). Put timings in the message footer next to the time.
- Effort: S. Files: `web/message-reasoning.js`, `web/message-timings.js`, `web/chat-shell.css`.

### F18. Low. Performance smells in CSS and motion
- Evidence: 11 uses of `box-shadow:var(--shadow)` across `web/*.css`, including the user and assistant bubbles (`web/chat-shell.css`, `.message.user` and `.message.assistant`); the token is defined in `web/palette.css` and `web/themes.css`. Message press feedback transitions `transform` and `filter` (`web/chat-shell.css`, `.message` and `.message.holding`). `--shadow` in dark themes is `#00000012` (about 7% alpha), so shadows are painted but barely visible. There is no `backdrop-filter`, which is good. Motion is disabled by `prefers-reduced-motion` at `web/styles.css` line 24 (global).
- Why it matters: a shadow on every bubble costs paint time during long scroll in WebView. Dark-theme shadows add cost with no visible effect.
- Fix: drop shadows from bubbles (use border and background only). Keep one floating-surface shadow token per theme with a visible value. Limit transitions to `transform` and `opacity`.
- Effort: S. Verification needed with a profile on the phone (unverified). Files: `web/chat-shell.css`, `web/palette.css`, `web/themes.css`.

### F19. Low. Image dock. Status line and extra row add noise
- Evidence: a permanent line reads "Image model: sd15.gguf · 512×512 · 20 steps · CFG 7.0 · euler_a" (`web/image-chat.js`, `refreshSummary`). The "Back to text chat" row is a full-width button under the status line (`build/screens-20261213T110924Z/06-drawer-settled.png`). The empty chat says "Open Options to set size, steps and CFG" (`web/chat-empty-state.js`).
- Why it matters: "CFG" and "euler_a" are unexplained, and the line repeats what the Options panel shows.
- Fix: show the summary only while generating or after a result. Use "Euler a" and "Guidance 7.0" in the label. Move "Back to text chat" into the header model menu.
- Effort: S. Files: `web/image-chat.js`, `web/chat-empty-state.js`, `web/image-back-to-text.js`.

### F20. Low. Skills entry points repeated
- Evidence: Skills is opened from the drawer footer (`web/app.js`, `drawer-skills`), from the composer sheet (`web/tool-controls.js`, `skill-picker-toggle`, and "Manage skills" in `web/skill-sheet.js`), and from Profile → Personalization (`web/personal-settings.js:25`, "Manage skills").
- Why it matters: four routes to one page; the drawer footer and Profile do the same thing.
- Fix: keep the composer sheet (where the choice is made) and one entry in Profile. Remove the drawer footer link or keep it as the only entry on the drawer.
- Effort: S. Files: `web/app.js`, `web/personal-settings.js`, `web/skill-sheet.js`.

### F21. Low. Empty and loading states
- Evidence: the fit label "Calculating RAM fit…" stays in each library row until the estimate arrives (`web/model-library.js`, `fit` element). Status shows "Connecting…" in the live region. "No models in the library." is a plain muted paragraph. The Admin empty state is one line (F14). `web/status-page.js` shows "Service unavailable" as a fallback text only.
- Why it matters: the loading label has no timeout or error branch in the rows I read, so a failed estimate could look like a permanent loading state (unverified: the error path in `model-library.js` was not fully traced).
- Fix: after a timeout or failure, show "RAM fit unknown: estimate failed" with a Retry. Give empty lists a short sentence and the next action.
- Effort: S. Files: `web/model-library.js`, `web/status-page.js`, `web/admin-pages.js`.

### F22. Low. Evidence hygiene for design review
- Evidence: `build/screens-20261213T110924Z/02-chat-page.png` shows the Status page, not Chat. All device screenshots in that folder are Midnight, the theme set on the device. No Light, Sand, Ocean or High contrast screenshot was found in `build/` or `docs/images/` for this build.
- Why it matters: theme-specific problems (F2, F18) cannot be reviewed from these images.
- Fix: rename screenshots from the page they show, and capture one set per theme (Light, Dark, Midnight, Sand, High contrast) at 390 px and 1280 px.
- Effort: S. Files: `build/` (evidence only).

### F23. Low. Chart series legibility in some themes
- Evidence (contrast against `--panel`, computed): Dark `--series-5` `#008300` 3.01:1 (the lowest in the set); Sand `--series-2` 3.39 and `--series-5` 3.82; Ocean `--series-2` 3.60 and `--series-5` 4.20. Light `--series-7` 3.88. `web/themes.css` and `web/palette.css` define them.
- Why it matters: graphics need 3:1 (WCAG 1.4.11). Dark-theme series 5 is at the limit. Series are also identified by colour alone unless a legend or pattern is used (not checked).
- Fix: raise Dark series 5 to about `#2fa02f` (to validate), darken Sand series 2. Add a shape or dash cue to charts.
- Effort: S. Files: `web/themes.css`, `web/chart.css`.

### F24. Low. Phone drawer and safe areas (unverified)
- Evidence: `build/screens-20261213T110924Z/05-drawer.png` shows the drawer starting below the status bar, which suggests the window handles insets. The drawer uses `padding:18px` with no `env(safe-area-inset-*)` (`web/chat-shell.css`, `.history-drawer`). Header, nav, toast and theme toggle do use safe-area insets (`web/styles.css`, `web/ui-spacing.css`).
- Why it matters: if the window does not inset content in some configurations (landscape, cutouts), the drawer's close button or first row could sit under system bars.
- Fix: add safe-area padding to the drawer top, left and bottom. Check in landscape on the phone.
- Effort: S. Verification needed on device (unverified). Files: `web/chat-shell.css`.

### F25. Low. Model-row insufficient state needs text, not colour alone
- Evidence: `web/models.css` marks insufficient rows with a 3 px `--muted` left bar and `--soft` background (`[data-fit=INSUFFICIENT]`). `FITS_WITH_STREAMING` uses a 3 px `--amber` bar. Both are colour and width only.
- Why it matters: partly covered by F5, but the rule should be stated: each fit state needs a text label.
- Fix: label "Does not fit", "Fits with streaming", "Fits" on the row. Keep the bar as decoration.
- Effort: S. Files: `web/models.css`, `web/model-library.js`.

## 3. Things that work well (keep)

- Five-page navigation with icons and visible labels, matching AGENTS (`web/navigation-icons.js`, `web/app.js` `pages`). The SVG icons are 24 px, aria-hidden, and inherit colour (`docs/images/composer-tools.png`, screenshot 02).
- Token architecture: every theme defines the same token set (`web/palette.css`, `web/themes.css`), and the High contrast theme reaches 21:1 for text. All text tokens I computed reach 4.5:1 on their surfaces in every theme (for example Light text 13.3:1 on panel, Ocean muted 4.88:1 on soft).
- Focus: a 3 px `--focus` outline with offset is applied to buttons, inputs and summaries (`web/styles.css`, `:focus-visible`).
- Reduced motion: one global rule disables animations and transitions (`web/styles.css` line 24), and the skill sheet and file viewer repeat the check.
- Safe-area insets in the header, bottom nav, toast and theme toggle (`web/styles.css`, `web/ui-spacing.css`).
- Drawer accessibility: `role=dialog`, `aria-modal`, `inert` when closed, focus trap, arrow keys and Escape (`web/history-drawer.js`, lines 92-101).
- Long-press message menu has keyboard and pointer routes (ContextMenu and Shift+F10 in `web/message-hold.js`), and focus returns to the message (`web/message-actions.js`).
- Enter sends, IME composition is respected (`web/chat.js:92`).
- Status honesty: unavailable values are labelled "Unavailable" rather than invented, and the Stop node action asks for confirmation (`web/status-page.js`, `web/status-hardware.js`).
- Models: "Already loaded", "Not a language model" and the blocked-row note are specific, and the Load/Reload action is labelled with the model name (`web/model-library.js`, `aria-label`).
- Image dock states are explicit: Stop, Vary, progress, "Generation stopped" and the reason-based error messages (`web/image-chat.js`).
- Admin: "Save this key" states that the secret is shown once, with copy and QR options (`web/admin-pages.js`).
- Hardware cards use real readings and an explicit "Unavailable" state for each sensor family (`web/status-hardware.js`).

## 4. Proposed token, spacing and type scale cleanup

Colour (per theme, no new themes):
- Add `--control-line` for borders of inputs, checkboxes, segmented outlines and composer, at 3:1 against `--panel` and `--bg`. Keep `--line` for dividers.
- Add `--floating-shadow` (visible value in dark themes) and use it only on menus, sheets and the composer. Remove shadows from message bubbles.
- Series colours: add a check to the existing theme checks, requiring 3:1 against `--panel` for each series token.

Type (six steps, minimum 12 px):

| Token | Size / line height | Use |
| --- | --- | --- |
| `--text-caption` | 12 / 1.35 | nav labels, timestamps, helper captions |
| `--text-small` | 13 / 1.45 | muted detail, metadata, status lines |
| `--text-body` | 15 / 1.5 | default UI text, chat chrome |
| `--text-message` | 16 / 1.65 | chat message body and file viewer prose |
| `--text-title` | 20 / 1.3 | section headings, header title |
| `--text-display` | 26 / 1.2 | page heading on phone, empty-state heading |

Map the existing 11, 14, 17, 22, 24, 25 and 30 px values onto these steps (or justify each exception in the component).

Spacing (keep `--space-1` to `--space-5` as 4, 8, 12, 16, 24 px and extend):
- Add `--space-6: 32px` and `--space-7: 48px`. Section gaps use `--space-6`; page gutters use `--space-4` on phone and `--space-5` on desktop.
- Replace literal paddings of 10, 14, 18 and 20 px with the nearest token, or document the exception in the component file.

Radius (five tokens):
- `--radius-sm: 8px` (chips, code, small buttons), `--radius-md: 12px` (buttons, inputs, rows), `--radius-lg: 16px` (cards, menus), `--radius-xl: 20px` (bubbles, sheets), `--radius-pill: 999px`. Map 3, 4, 6, 7, 9, 10, 14, 18, 22 and 24 px onto these, and the rem values.

Touch and size:
- `--touch-min: 44px` for every command; `--touch-comfort: 48px` for list rows and menu items. Remove `min-height:0` overrides for commands.

Breakpoints (document in `web/ui-spacing.css`):
- 420 px (narrow phone), 650 px (phone), 1024 px (desktop rail and drawer pinning), and one wide layout at 1280 px if F15 is adopted. Remove 350, 400, 850 and 900 px rules, or keep them only where a component genuinely breaks.

Motion:
- `--motion-fast: 150ms`, `--motion-base: 200ms`, `--ease-standard: ease-out`. The reduced-motion rule stays global.

Cleanup order:
1. Delete the duplicate `:root`, `.app-header`, `.page-actions` and `.message.*` rules, keeping the last correct one.
2. Reformat `web/styles.css`, `web/chat-shell.css` and `web/models.css` to one rule per line.
3. Introduce tokens file by file, checking screenshots at 390 px per theme after each file.

## 5. Quick wins (each under one hour)

1. F1: move the image prompt to a full-width row; keep the panel open or collapsed as decided (`web/chat-shell.css:75`).
2. F2: add `--control-line` in the theme blocks and use it for input borders (`web/palette.css`, `web/themes.css`, input rule in `web/styles.css`).
3. F11: give `.model-context-info` 44 px and remove `min-height:0` from `.message-time>summary` (or make the whole row the target).
4. F3: replace "KV F16 … compute buffer … RAM budget" with plain labels in `web/model-context.js:40`.
5. F10: nav labels and timestamps from 11 px to 12 px.
6. F7: stop changing the header theme button label and `aria-pressed` together.
7. F8: remove the H2 that repeats the active tab on Profile, and reduce the gap above section headings.
8. F19: "euler_a" becomes "Euler a", and "CFG 7.0" becomes "Guidance 7.0" (or a tooltip explaining CFG).
9. F16: remove `aria-live` from the message list; use the status element for replies that complete.
10. F23: raise Dark `--series-5` and check the 3:1 rule.
11. F20: remove the drawer-footer Skills link, or the Profile one.
12. F22: rename the screenshot files to the page they show.

## 6. Larger redesign candidates

- One tools sheet (F6): a single row component for every item in the + menu, with an icon, a title, a one-line description and a visible switch. Also used for Attach, Skills and the sliders.
- Models card (F3, F5): each model is a card with one state label, one primary action and one "Details" sheet. Show the RAM budget as a stacked bar (weights, conversation memory, working memory, free margin), with plain labels and a legend. Depends on measured values, which the app already has in part (`model-context.js`, `model-memory.js`).
- Status dashboard (F4): grouped cards (Device, Memory, CPU, Thermal, Service) with one primary value each, and a Details sheet for topology and sensor sources.
- Desktop shell (F15): a left rail at 900 px and up, reusing the nav icons and the drawer's chat list. Single reading column for chat, and full-width grids for Status and Admin.
- Image workspace (F1, F19): a gallery and an inspector instead of a dock inside the chat. This is larger because the generation job and chat history are coupled today.
- Administration first screen (F14): key list first, with "Connect a device" as a sheet from the header action.

## 7. What I could not verify

- Rendering: nothing was run in a browser or on the phone. Layout and spacing findings come from screenshots of one build and from CSS. Light, Sand, Ocean and High contrast screens were not seen.
- Contrast: computed from solid tokens only. Tinted surfaces (`color-mix()` error bubbles, selected states, `--soft` over `--bg`) and text on images were not computed.
- Assistive technology: no screen reader or keyboard-only run. Findings F7, F9, F16 and F24 need a check on device.
- Performance: no profile. F18 is a reading of CSS, not a measurement.
- Behaviour: the error path of "Calculating RAM fit…" (F21) and the Models "Model settings" entry (`web/models-page.js:37`) versus the row's "Model preset" were not fully traced.
- Desktop: no render at 1280 or 1920 px (F15).
- Not read in full: `web/model-context.js`, `web/model-memory.js`, `web/work-ui.js`, `web/skill-sheet.js`, `web/chat-empty-state.js`, and the Work project views.

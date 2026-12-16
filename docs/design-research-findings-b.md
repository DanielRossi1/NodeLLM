# NodeLLM UI/UX design research: findings by area (part 2 of 2)

Parent: [design-research.md](design-research.md). Part 1: [design-research-findings-a.md](design-research-findings-a.md).

### 2.6 Accessibility

- **Contrast.** Text needs 4.5:1 against its background, 3:1 for large text
  [doc: WCAG 1.4.3]. The repo's measured ratios (`docs/design.md`) meet this.
- **Non-text contrast.** Visual information needed to identify a control and its
  state (selected, focused) needs 3:1 against adjacent colours; inactive
  components are exempt; hover treatments are supplemental [doc: W3C Understanding
  1.4.11]. Practical consequence: tab selection, toggles, checkboxes and focus
  rings all need 3:1 in every theme. `docs/design.md` says the border `line`
  token is decorative at 1.3-2.3:1; that is acceptable only where the border is
  not the sole identifier of a control.
- **Focus ring.** Use a two-colour focus technique with at least 9:1 between the
  two indicator colours, so one colour meets 3:1 on any background [doc: W3C
  technique C40]. A grey ring at 2.3:1 fails [doc: 1.4.11 example].
- **Focus not obscured.** WCAG 2.2 SC 2.4.11 (AA) requires that a focused
  control is not entirely hidden by sticky content; partial overlap is allowed
  [doc: W3C Understanding 2.4.11]. This matters for the sticky composer, top
  bars and the image dock.
- **Target size.** WCAG 2.2 SC 2.5.8 (AA): pointer targets at least 24 by 24 CSS
  px, with spacing and inline exceptions [doc]. NodeLLM's standard should be
  higher (48 px for primary actions) because of phone use and Android guidance.
- **Reduced motion.** `prefers-reduced-motion: reduce` signals a request for fewer
  non-essential animations; replace motion with simpler changes, do not just
  delay them [doc: MDN]. Apply it to the drawer, expanding panels, progress
  shimmer and typewriter text.
- **Screen readers.** Use native elements (`button`, `nav`, `dialog`) before ARIA;
  label icon-only controls; announce state changes once in a `role="status"`
  region (the theme picker already does this per `docs/design.md`).
- **Language.** `project instructions file` requires English interface text. Use `lang="en"` on
  the document and keep saved user content in its original language.

### 2.7 Dark mode

- **Not pure black.** Material's dark-theme guidance uses dark grey surfaces so
  elevation can be shown by lighter overlays; it notes that pure black can cause
  eye strain with bright content and that true black is mainly for OLED power
  saving [doc/secondary: m2.material.io dark theme, from search excerpt; the page
  was not fetched].
- **Elevation by tint.** Higher surfaces are slightly lighter. Material 3 uses
  tonal overlays and marks surface-tint colour as deprecated in favour of
  elevation tokens [secondary; check the API version the project targets].
- **Saturated colours on dark.** Large saturated fields on dark surfaces vibrate;
  keep accent colour to small areas [opinion].
- **Project fit.** NodeLLM's dark theme (`#111e20`, `#192a2c`) already follows
  this. The eight theme set and tests in `tools/theme_tokens_checks.mjs` are a
  good base. Extend the check to 1.4.11 for controls and focus, not only text.

### 2.8 Perceived performance and layout stability

- **Response-time thresholds.** 0.1 s, 1 s and 10 s limits and the percent-done
  requirement beyond about 10 s [doc: NN/g response-time articles]. These are
  guidelines; the exact limits vary with context [doc].
- **Skeletons.** Use skeletons only where the layout is known and the wait is
  more than about a second; otherwise show the real empty frame with a status
  line [opinion]. Reserve space for images, charts and expanding panels to avoid
  layout shift.
- **Optimistic UI.** Show the user's message immediately with a pending state and
  roll it back with a visible error if the node rejects it [opinion, common
  practice]. The queue position must come from the node, not be guessed.
- **Scroll anchoring.** When content above the viewport changes (expanding
  reasoning, images loading), keep the user's position; the Smashing article does
  not cover scroll anchoring, so test this on device [gap].

### 2.9 WebView-specific pitfalls

- **Viewport height.** `100vh` can be larger than the visible area on mobile
  browsers. MDN describes `dvh` as tracking the dynamic viewport as browser UI
  expands or retracts [doc: MDN length units]. MDN does not state how `dvh`
  behaves when the on-screen keyboard opens. That must be tested on the device,
  not assumed.
- **Keyboard.** The on-screen keyboard can shrink the visual viewport without
  changing the layout viewport. Use `visualViewport` (height, offsetTop) to keep
  the composer above the keyboard [doc: MDN VisualViewport]. The repo already has
  `web/keyboard-viewport.js` and hides the main navigation while `keyboard-open`
  is set (`web/chat-shell.css`). Verify both on the target WebView.
- **Safe areas.** Use `env(safe-area-inset-*)` for the bottom navigation and
  composer. Apple guidance: safe areas exclude navigation bars, tab bars and
  toolbars, and change with orientation and bar visibility [doc: Apple HIG
  layout, search excerpt]. The same principle applies to Android system bars.
- **Tab bar visibility.** Apple: keep the tab bar visible when people move
  between sections; hiding it makes people lose track of where they are [doc:
  Apple HIG tab bars, excerpt]. This argues against hiding the NodeLLM bar when
  the drawer or a sheet opens.
- **Tab count and overflow.** Apple: fewer tabs are easier to navigate; a "More"
  tab hides content. The five-tab figure in Apple's guidance applies to
  user-customisable lists [doc: excerpt].
- **Hidden tabs and roles.** Apple advises against hiding or disabling tab
  buttons when content is unavailable; explain instead. NodeLLM's client view
  (Chat, Models read-only, Profile) and master view (plus Status and
  Administration) differ by role, not by content availability. This is a
  judgment call; see open question Q3.
- **Scroll performance.** Keep long transcripts in a single scroll container,
  avoid rebuilding nodes on each token, and use `contain` or content-visibility
  for long lists where supported [opinion; test on device].
- **Touch latency.** Use `pointerdown`/`click` carefully; avoid hover-only
  affordances; do not block touch with 300 ms-style delays (modern WebViews do
  not need them when `touch-action` and viewport meta are correct) [opinion].

### 2.10 Design-system hygiene (measured in this repo)

Measured by grep on `web/*.css` on this date:

- 17 stylesheets, about 565 lines in total.
- About 17 distinct `font-size` values, including many 11 px, 12 px and 13 px
  labels. 11 px is below what most accessibility guidance recommends for body
  labels [opinion].
- At least 12 distinct `border-radius` values (8, 10, 12, 14, 16, 18, 999 px,
  and `.6rem`, 50%).
- 18 `box-shadow` declarations.
- `dvh` is used in about 8 places (menus, sheets, images); `100dvh` in one.
- `prefers-reduced-motion` appears in 4 places across `web/`.
- Touch-size rules use 44 px and 48 px both (`min-height`).

Recommendations: a typography scale of 5-7 named steps, a radius scale of 3-4
steps, a shadow scale of 2-3 steps, and a spacing scale (for example 4, 8, 12,
16, 24, 32) enforced through tokens. Keep Bricolage Grotesque for titles only,
as in `docs/design.md`; a single text-family system is easier to keep consistent
and is what the local design skill recommends ("one family or two, clearly
distinct").


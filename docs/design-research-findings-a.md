# NodeLLM UI/UX design research: findings by area (part 1 of 2)

Parent: [design-research.md](design-research.md). Evidence grades as defined there.

## 2. Findings by area, with sources

### 2.1 Material 3 and Material 3 Expressive (Android)

- **Navigation bar, 3 to 5 destinations.** Material 3 nav bars hold three to
  five destinations, each with an icon and a label; only the current destination
  carries the active indicator [doc/secondary: m3.material.io navigation bar
  guidelines, excerpt returned by search; the page body itself did not fetch].
  NodeLLM's five destinations are at the upper bound and are acceptable.
- **Label visibility.** The Android API default (`LABEL_VISIBILITY_AUTO`) hides
  inactive labels when there are four or more items; `LABEL_VISIBILITY_LABELED`
  forces them visible [doc: developer.android.com `LabelVisibilityMode`, via
  search excerpt]. The project rule "etichette visibili" therefore needs an
  explicit labelled mode in any native bar and an always-visible label in the
  WebView bar.
- **Expressive changes.** Material 3 Expressive introduces spring-based motion,
  shape morphing, floating and flexible toolbars and a shorter navigation bar
  [secondary: Android Authority deep dive; Android Developers pages returned 404
  in this session]. Some numeric details reported by secondary sources (for
  example a 64 dp versus 80 dp bar height) were **not verified** and must not be
  used without checking the official spec. Expressive is a styling option; it
  does not change the navigation model.
- **Expressive guidance on emphasis.** Secondary sources recommend limiting
  expressive "hero moments" to one or two per flow and never using colour or
  shape as the only state signal [secondary, opinion-leaning]. This matches the
  NodeLLM rule of one characteristic element (the drawer).
- **Touch targets.** Android accessibility guidance: elements that users interact
  with should be at least 48 dp wide and high; Material density guidance sets a
  48 x 48 dp default target with at least 8 dp between targets [doc/secondary:
  support.google.com accessibility answer 7101858; material.io density page].
  The visible icon may be 24 dp with a larger padded target [doc].
- **State layers.** Material 3 expresses hover, focus, pressed and dragged states
  as translucent overlays of the on-colour. Exact opacity values were **not
  fetched** in this session; the commonly cited values are hover 8 %, focus 12 %,
  pressed 12 %, dragged 16 % [prior]. Verify before relying on them.
- **Colour roles.** Material 3 uses paired roles (`primary` with `on-primary`,
  `surface` tones, `outline`, `error`) and surface-container tonal levels. The
  colour-roles page body did not fetch; the pairing principle is [prior]. NodeLLM
  already follows the pairing idea with `accent`/`on-accent` and `panel`/`text`.
- **Dynamic colour.** Android's dynamic colour derives a palette from the
  wallpaper. For NodeLLM it is **not recommended** as the default: the project
  palette (petrol, copper, lime, mineral) is a stated identity requirement in
  `project instructions file` and `docs/design.md`. If offered, it should be an opt-in theme,
  not the baseline [opinion].
- **Typography scale.** Material 3 defines a named type scale (display, headline,
  title, body, label, each with small/medium/large). Use it as a naming model
  even though NodeLLM uses its own font stack [prior; page not fetched].
- **Shape.** Material 3 uses shape tokens (corner-size steps). Useful as a
  principle: few radius steps, applied by role (chip, card, sheet, input).

### 2.2 Conversational and AI chat UI patterns

- **Composer and actions below the input.** A design-team write-up comparing
  other mainstream assistant UIs reports that tool/attach
  actions usually sit below or beside the input and that send is at the trailing
  edge [secondary: GitHub issue meta/astryx #297, a single team's observations;
  not an official spec]. NodeLLM's "+" on the left and send on the right matches
  this common pattern [opinion: well-established].
- **Streaming.** Show tokens as they arrive, show a clear "generating" state and a
  stop control, and keep partial output when a response is stopped, offering
  Continue and Regenerate [secondary: multiple 2026 guides; consistent across
  them, but not product documentation].
- **Stable streaming.** The Smashing Magazine article on streaming content
  (May 2026) gives concrete rules [doc, fetched]:
  - Auto-scroll only while the user is near the bottom. Treat a gap of more than
    60 px from the bottom as "the user scrolled up" and stop following.
  - Use a small threshold so a new line does not count as a user scroll.
  - Resume following when the user returns to the bottom; reset the flag at the
    start of each new stream.
  - Append text to a live node instead of rebuilding the DOM; batch chunks to one
    update per animation frame.
  - Under `prefers-reduced-motion`, skip typewriter effects and disable blinking
    cursors.
- **NN/g on autoscroll.** NN/g's chatbot guidelines say not to autoscroll users to
  the end of a response that streams in; keep the view at the start of the new
  message [doc, fetched: nngroup.com AI chatbot design guidelines]. The same page
  recommends progressive disclosure to keep chats short, suggested follow-ups as
  buttons, the ability to resize or enlarge visual answers, and save/share of
  useful content.
- **Accessibility of streaming text.** Set `aria-busy` while streaming and
  announce the finished answer once, instead of announcing each token [secondary,
  team recommendation]. Word-by-word live regions fragment speech.
- **Message actions.** Copy, regenerate, edit and branch are the standard set.
  Hover/focus reveal is common on desktop; on touch the equivalent is long-press,
  which NodeLLM already uses (`project instructions file`). A visible, always-reachable action is
  still needed for keyboard and screen-reader users.
- **Thinking and reasoning display.** Open WebUI issue reports show that
  reasoning blocks fail in practice when the server does not separate reasoning
  from content, when thinking tags leak from templates, and when no indicator is
  shown while a model is thinking inside a child block [doc: GitHub issues #9421,
  #29531 open-webui; secondary]. Lessons: (a) the app, not the model text, owns
  the boundary between reasoning and answer; (b) show an explicit "thinking" state
  even when the reasoning is hidden; (c) keep reasoning collapsed by default and
  never let it replace the answer.
- **Tool-call cards.** Production assistants surface tool calls as first-class
  events with a name, arguments summary, status and result, not as log lines
  [secondary: Metacto article, opinion-leaning]. Unsloth Studio documents local
  tool calling with a per-model toggle and built-in code execution and web search
  [doc/secondary: unsloth.ai tool-calling guide; Unsloth GitHub README]. The
  NodeLLM model-tools plan (`docs/model-tools-plan.md`) should follow the same
  "toggle + visible card" pattern.
- **Artifacts, canvas, previews.** Generated files, charts and HTML previews
  belong in a side or full-screen view with an explicit open action, not inline
  as unbounded blocks [opinion; consistent with NodeLLM's "interactive in chat,
  portable copy only on save or share" rule in project instructions file].
- **Model picker.** Local UIs commonly show the active model and a short
  capability line (context, vision, tools, thinking) next to the picker and keep
  switching out of the conversation flow [secondary]. NodeLLM's rule that only
  the master loads models fits this: clients see a read-only model status.
- **Empty states and onboarding.** Empty chat states should be an invitation to
  act (suggested prompts as buttons) rather than marketing copy [NN/g, secondary;
  consistent with the local design skill's "an empty screen is an invitation
  to act"].
- **Error states.** Errors must say what happened, what the user can do, and
  whether the work was saved [opinion; NN/g response-time guidance applies to
  the waiting part].

### 2.3 Image generation UX

- **Parameter panels.** Third-party products (Scenario, Ideogram, Recraft,
  Leonardo) place generation parameters in a panel next to or above the prompt,
  with presets that bundle model, style and size, and a seed or variation control
  [secondary: product help pages returned by search; not official design guidance].
  NodeLLM's collapsible image settings above the prompt bar (recent commits) are
  consistent with this.
- **Details and reuse.** A details view that shows prompt, settings and actions,
  placed on the side on desktop and at the bottom on phones, is a common pattern
  [secondary: Ideogram help]. Reuse-settings actions are standard.
- **Progress.** Image generation typically exceeds one second and often ten.
  Apply NN/g thresholds: show a determinate or staged indicator, elapsed time and
  a cancel action [doc: NN/g response-time guidance].
- **Variations and history.** Keep history as a row of thumbnails with the
  parameters of each; variations are a new item linked to its parent, not an
  overwrite [opinion].
- **Research gap.** The search did not return current mainstream chat assistants or
  Midjourney image UI documentation. Do not copy those UIs from memory; check them
  directly before making claims.

### 2.4 Dashboards on small screens (Status, Administration)

- **Glanceability.** Mobile dashboards should be as simple as possible; heavy
  visual density signals insufficient focus [secondary: ArcGIS mobile dashboard
  documentation, a geospatial vendor, so context differs].
- **KPI with context.** Pair each KPI with a comparison, a sparkline or a bar
  against a limit where one exists [secondary, opinion-leaning]. NodeLLM must not
  invent thresholds: `docs/design.md` already forbids alarm thresholds that are
  not measured. Show the reading, its unit, its timestamp and "not available" when
  no sensor exists.
- **Stack on narrow screens.** Summary first, then detail, stacked vertically;
  do not shrink a desktop grid [secondary; consistent with the existing
  `docs/status-hardware.md` plan].
- **Progressive disclosure.** Expand a component for details (RAM breakdown,
  sensors, request log) instead of showing all at once [opinion; ArcGIS also
  notes that mobile users may lack a pointer, so avoid hover-only details].
- **Charts.** Avoid legends that repeat labels and keep text short. Colour series
  alone does not identify series; use labels or a table [secondary; also
  `docs/design.md` notes low contrast of series colours on light themes].
- **Queue and key management.** A queue is best shown as an ordered list with
  priority, owner, age and state; key management as a table on wide screens and a
  list of cards with an overflow menu on phones. Destructive actions (revoke,
  delete) need confirmation that names the key [opinion].

### 2.5 Model library and download UX

- **Progress.** Show percentage, bytes done and total, speed and time remaining
  only when measured. Separate states: downloading, paused, resuming, verifying,
  installed, failed [opinion; aligns with `project instructions file`].
- **Resume.** llama.cpp's downloader was reworked so interrupted GGUF downloads no
  longer start from zero [doc: Docker blog, October 2025]. Hugging Face forum
  reports show that progress bars can misreport resumed bytes when the transfer
  path changes, so the app must compute progress from bytes on disk, not from the
  transfer library's initial value [secondary: discuss.huggingface.co thread].
- **Verification.** Verify the file size and, where the Hub provides it, the
  SHA-256 digest before installing. One secondary source says llama.cpp's `-hf`
  path documents selection and download but not digest verification [secondary;
  unverified in the upstream README here]. NodeLLM's own verification should not
  depend on that.
- **RAM-fit verdicts.** Three states are needed: fits (positive estimate with
  basis), does not fit (negative with the amount short), and metadata
  insufficient (unknown). A GGUF memory estimator reports deviation from actual
  use of roughly 100 MiB in its own evaluation [secondary: gguf-parser-go README;
  self-reported]. Show the estimate as "about" with its components (weights, KV
  cache, context/output, runtime margin), as `docs/automatic-limits.md` already
  intends.
- **Risk communication.** Use text plus icon plus position, not colour alone.
  Explain the consequence ("may be slow or fail to load") and the remedy ("lower
  context" or "choose a smaller quantisation"). Avoid promising speed; the project
  shows measured speeds only (project instructions file).
- **Quantisation choice.** Quantisation changes download size, load memory and
  quality together [secondary, runaihome]. Show all three, not a single "best"
  label.


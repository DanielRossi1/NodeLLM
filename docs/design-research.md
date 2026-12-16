# NodeLLM UI/UX design research

Status: research note, not a contract. Nothing here is implemented or verified on
the phone. Evidence grade is marked per claim: **[doc]** = primary or official
documentation read in this session; **[secondary]** = vendor blog, article or
search excerpt; **[opinion]** = practitioner judgment; **[prior]** = background
knowledge not re-checked in this session. Where a source could not be fetched,
that is stated.

Scope: the WebView UI in `web/` (Chat, Work, Status, Models, Administration,
Profile, image dock), light/dark themes, phone screen and LAN browser.
Design direction and tokens come from `docs/design.md`; the visual brief from
`project instructions file` (section "Interfaccia") and `the local design skill file (not published)`.

---

## 1. Executive summary: ten prioritised principles

1. **The node is honest about its state.** Every status, RAM verdict, download
   and queue value is either measured, estimated (labelled as an estimate with
   its basis) or explicitly unknown. Never a colour-only verdict. This is already
   a project rule (project instructions file: "valori reali e sensori non disponibili espliciti")
   and the research supports it for trust and for risk communication.
2. **Chat is the primary surface and must stay stable.** The composer does not
   move, the transcript does not jump, and settings live behind the "+" menu.
   Streaming must not steal the scroll position (NN/g; Smashing 2026).
3. **Progressive disclosure, not hidden state.** Thinking, tool calls, RAM
   breakdowns and per-request details are collapsed by default but one tap away,
   with a visible summary line that says what is inside.
4. **Use the response-time thresholds as the feedback contract.** Under about
   0.1 s show the result; up to about 1 s keep the user's flow; beyond about 1 s
   show that work is happening; beyond about 10 s show determinate progress and a
   cancel or pause action [doc, NN/g].
5. **Five destinations, always labelled, always in the same order.** Labels stay
   visible on every tab; the active indicator marks only the current destination
   [doc/secondary, Material 3 and Android API]. Role-based differences (master vs
   client) must be explained, not silently rearranged.
6. **One system of tokens.** The app already has 36 colour tokens per theme. It
   does not yet have a comparable scale for type sizes (about 17 distinct
   `font-size` values in `web/*.css`), radii or shadows. Reducing these to named
   steps is the cheapest path to consistency.
7. **Dark themes use tinted surfaces, not pure black, and every control state is
   measurable.** Elevation is expressed by a small step in surface lightness;
   text and component states meet WCAG 1.4.3 and 1.4.11 thresholds in every
   theme, including focus rings [doc].
8. **Touch targets are at least 48 px for primary actions, 24 px as an absolute
   floor.** The repo currently uses 44 px as its floor (`docs/design.md`).
   Android's own accessibility guidance uses 48 dp [doc/secondary]; WCAG 2.2
   2.5.8 sets 24 CSS px as the AA minimum [doc].
9. **Design for the WebView, not for a desktop browser.** Use `dvh`/`svh` and
   `visualViewport` for keyboard and browser-chrome changes, respect safe-area
   insets, keep scroll containers explicit, and test on the device. Several
   WebView behaviours cannot be settled by documentation alone.
10. **Motion answers actions and respects reduced motion.** One orchestrated
    moment (the drawer) is enough. Everything else is state change with minimal
    motion. `prefers-reduced-motion` must remove or replace motion [doc, MDN].

---

## 3. Where the detail lives

- Findings by area with sources: [part 1](design-research-findings-a.md) (2.1 Material, 2.2 chat, 2.3 image, 2.4 dashboards, 2.5 model library) and [part 2](design-research-findings-b.md) (2.6 accessibility, 2.7 dark mode, 2.8 performance, 2.9 WebView, 2.10 design-system hygiene).
- Recommendations R1-R32 mapped to Chat, Work, Status, Models, Administration, Profile, image dock and the navigation shell: [recommendations](design-research-recommendations.md).

## 4. Anti-patterns to avoid

- Colour as the only signal for fit, error, selected, online or priority
  (WCAG 1.4.1; Material state guidance).
- Pure black surfaces everywhere; saturated colour on large dark fields.
- Auto-scrolling a streamed answer while the user has scrolled up (NN/g; Smashing).
- Rebuilding the whole transcript on every token.
- Reasoning text that replaces or precedes the answer by default.
- Spinners with no elapsed time or cancel after about 10 seconds (NN/g).
- Progress bars that start at zero after a resume (HF forum issue).
- Estimates shown as facts, or speed promises before a measurement.
- Invented thresholds, alarms or percentages with no sensor behind them
  (`docs/design.md`; project instructions file).
- Hover-only details, tooltips as the only label, or long-press as the only way
  to reach an action.
- Icon-only navigation or tabs without visible labels.
- Hiding tabs or controls because content is currently empty instead of
  explaining why (Apple).
- Hiding the bottom bar whenever a sheet opens.
- Dynamic colour as the default that replaces the project palette.
- `100vh` for full-height layouts on mobile; fixed pixel heights for the
  composer.
- A proliferation of radius, shadow and font-size values: each new literal makes
  the system harder to keep consistent.
- Animated "hero" moments on every screen (the local design skill calls this
  out as a generic default).
- Numbered markers or uppercase eyebrow labels that do not encode a sequence
  (local design skill).
- Copying competitor UIs from memory; the research gap for image UIs must be
  closed with direct checks first.

---

## 5. Open questions

- **Q1.** Target device set for performance and reading tests: which Android
  versions and WebView engine versions are supported? The `dvh`, keyboard and
  safe-area findings must be checked on the actual WebView version, which this
  research could not determine.
- **Q2.** Should primary touch targets be 48 px everywhere, or 44 px as currently
  documented? Decision affects the density of Status and history lists.
- **Q3.** Client tabs: should Status and Administration be hidden for clients
  (role-based, stable positions for the rest), shown disabled with an
  explanation, or moved into Profile? Apple's guidance discourages hiding
  unavailable tabs, but this is a role difference, not missing content.
- **Q4.** Does the WebView report `100dvh` changes when the on-screen keyboard
  opens? Needs a device test with the composer focused.
- **Q5.** Long-press is the only action menu on touch. Is an always-visible
  keyboard/screen-reader equivalent acceptable without a visible control, or
  should a small non-decorative "more" button be added?
- **Q6.** Thinking display: should reasoning show elapsed time or token counts?
  Token counts are measurable; the project should show only measured values.
- **Q7.** Does NodeLLM need a light "canvas" for generated HTML or charts in
  Work, or is the existing preview enough? The answer determines whether R15's
  layout needs a third region.
- **Q8.** Current image-generation UIs (mainstream chat assistants and Midjourney) were not
  checked in this session. Before finalising R29-R30, inspect them directly for
  progress and history patterns; do not copy from memory.
- **Q9.** Material 3 Expressive component numbers (bar height, shape library
  size, state-layer opacities) need checking on the official developer
  documentation, which returned 404 or title-only pages in this session.
- **Q10.** Should the English interface use the system date/number format
  (`docs/design.md` says device locale) and is that consistent with the
  "English interface" rule for dates?

---

## 6. Evidence gaps and how to close them

| Gap | Command or action to close it |
| --- | --- |
| Material 3 numbers (nav bar, state layers, colour roles) | Open m3.material.io pages in a browser, copy the spec tables into a dated note |
| WebView `dvh`/keyboard behaviour | On the phone: focus the composer, log `visualViewport.height` and `innerHeight`, compare with `100dvh` |
| Safe-area insets in the app WebView | Read `env(safe-area-inset-bottom)` in devtools on device |
| Reduced-motion behaviour | Emulate `prefers-reduced-motion: reduce` in the WebView and browser; check the drawer and typewriter |
| Current image-UI patterns | Use the browser tools (`.tools/` skill or the built-in browser) to view one current product's image panel and note dimensions |
| RAM estimate accuracy | Compare the planner's estimate with `dumpsys meminfo` on device after a load |
| Contrast of new tokens | `node tools/theme_tokens_checks.mjs` after any token change |

These are research-quality checks; they do not replace the project's verification
contracts (`docs/verification.md`, `docs/measurement-rig.md`).

---

## 7. Source list

Primary or official (read in this session unless noted):

- NN/g, AI chatbot design guidelines: https://www.nngroup.com/articles/ai-chatbots-design-guidelines/ (fetched)
- NN/g, Response time limits: https://www.nngroup.com/articles/response-times-3-important-limits/ (search excerpt)
- Smashing Magazine, Designing stable interfaces for streaming content (May 2026): https://smashingmagazine.com/2026/05/designing-stable-interfaces-streaming-content/ (fetched)
- W3C WCAG 2.2, Target Size (Minimum) 2.5.8: https://www.w3.org/WAI/WCAG22/Understanding/target-size-minimum.html (fetched)
- W3C WCAG 2.2, Focus Not Obscured (Minimum) 2.4.11: https://www.w3.org/WAI/WCAG22/Understanding/focus-not-obscured-minimum.html (fetched)
- W3C WCAG 2.2, Non-text Contrast 1.4.11: https://www.w3.org/WAI/WCAG22/Understanding/non-text-contrast.html (search excerpt)
- W3C WCAG 2.2, Focus Appearance 2.4.13: https://www.w3.org/WAI/WCAG22/Understanding/focus-appearance.html (search excerpt; AAA)
- W3C technique C40 (two-colour focus indicator): https://www.w3.org/WAI/WCAG22/Techniques/css/C40.html (search excerpt)
- Android, Touch target size: https://support.google.com/accessibility/android/answer/7101858 (search excerpt)
- Material 3, Navigation bar guidelines: https://m3.material.io/components/navigation-bar/guidelines (search excerpt; body not fetched)
- Android API, LabelVisibilityMode: https://developer.android.com/reference/com/google/android/material/bottomnavigation/LabelVisibilityMode (search excerpt)
- Apple HIG, Tab bars (page updated June 8, 2026 per excerpt): https://developer.apple.com/design/human-interface-guidelines/tab-bars (search excerpt; body not fetched)
- MDN, prefers-reduced-motion: https://developer.mozilla.org/en-US/docs/Web/CSS/Reference/At-rules/@media/prefers-reduced-motion (search excerpt)
- MDN, VisualViewport: https://developer.mozilla.org/en-US/docs/Web/API/VisualViewport (search excerpt)
- MDN, length units (dvh): https://developer.mozilla.org/en-US/docs/Web/CSS/Reference/Values/length (search excerpt)
- Material 2, Dark theme: https://m2.material.io/design/color/dark-theme.html (search excerpt; body not fetched)
- Open WebUI issues on reasoning display: https://github.com/open-webui/open-webui/issues/9421 and https://github.com/open-webui/open-webui/issues/29531 (search excerpt)
- Docker, Resumable GGUF downloads for llama.cpp (October 2025): https://www.docker.com/blog/llama-cpp-resumable-gguf-downloads/ (search excerpt)
- Hugging Face forum, resume behaviour: https://discuss.huggingface.co/t/is-hf-download-really-auto-resume/175105 (search excerpt)
- Unsloth, Tool calling guide: https://unsloth.ai/docs/basics/tool-calling-guide-for-local-llms (search excerpt)
- Unsloth GitHub README: https://github.com/unslothai/unsloth (search excerpt)

Secondary or vendor (treat as opinion or context):

- Android Authority, Material 3 Expressive deep dive: https://www.androidauthority.com/google-material-3-expressive-features-changes-availability-supported-devices-3556392/
- GitHub, meta/astryx issue 297 on chat composer layouts: https://github.com/meta/astryx/issues/297
- Metacto, AI chat UX patterns: https://www.metacto.com/blogs/ai-chat-ux-patterns-production
- runaihome, llama.cpp -hf download: https://runaihome.com/blog/llama-cpp-hf-repo-download-verify-quantization-2026/
- gguf-parser-go: https://github.com/thxcode/gguf-parser-go
- ArcGIS, Dashboards on mobile devices: https://doc.arcgis.com/en/dashboards/11.1/reference/dashboards-on-your-smartphone.htm
- Scenario, Ideogram, Recraft, Leonardo help pages (image UI context only): https://help.scenario.com/en/articles/overview-of-the-image-generation-interface , https://docs.ideogram.ai/using-ideogram/ui-overview/ui-components/details-panel , https://www.recraft.ai/docs/recraft-studio/image-generation/prompt-panel

Not fetched or not found in this session: Android Developers Material 3 Expressive
pages (404), Material 3 colour roles and state-layer pages (title only or 404),
WebKit/`100dvh` keyboard behaviour (no result), chat assistants/Midjourney image UIs
(no result), Jan and PocketPal chat UIs (no result), server-monitoring dashboard
standards (no 2026 standard found).

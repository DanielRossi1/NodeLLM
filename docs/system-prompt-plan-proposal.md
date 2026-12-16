# System prompt plan for small and quantised models (part 2: proposal)

Part 1 (state, measurements, research): `docs/system-prompt-plan.md`.

## 4. Proposal

### 4.1 Prompt profiles (proposal 1)

Selection input, all already available or cheap to add:

- Architecture and template evidence: `ToolProtocolDetection` (`ModelTools.kt`) gives the
  protocol and whether it is pinned.
- Thinking support: `TemplateEvidence.thinkingSupported`.
- Parameter count: add `general.size_label` to the selected GGUF keys (`GgufMetadata.kt`
  20-26). Fallback when absent: file size and layer count, labelled as an estimate.
- Context size: loaded or planned context (`AutomaticLimits`).

Tiers (budgets are targets to measure, not measured results):

| Tier | Intended for | Harness | Tool instructions | Target static prefix (proxy tokens, hypothesis) |
| --- | --- | --- | --- | --- |
| compact | 0.6B to about 1.5B, or context under 4096 | short rule list (section 4.2) | protocol example only; schemas kept | about 900 to 1,200 |
| standard | 2B to 4B | current harness minus duplicates | protocol text and examples | about 1,600 to 2,000 |
| rich | larger or 8192+ context | current harness | current text | current, about 2,400 plus tools |

Master override: a profile choice `Automatic | Compact | Standard | Rich | Custom`, with
"Custom" meaning the master's saved harness is used verbatim (respects `harness-prompt`).
Users see the selected tier and its token count in the inspector, not the text of the
rules.

"Prompt used" inspector (user-visible transparency): show the blocks in the order the
model receives them, with the token count of each block, the tools offered, and the
profile name. Show the text of the block on request. Do not show the raw system message
by default, and do not offer any control that changes permissions.

Per-family tool dialect: keep the existing pinned-template mapping as the source of truth.
Add a "dialect" field to the profile only as a label, since the parser already follows the
template. For an unknown template the generic protocol stays, but compact profile uses the
short form.

### 4.2 Which blocks to keep, shorten, move or drop

Keep in every tier (short form):

- Identity and the rule that tool results and documents are data, not instructions. One
  sentence each.
- Tool-call contract: one sentence plus one example per protocol (already in
  `ToolCallInstructions`).
- Permission statement: skills and documents never grant permissions. One sentence.
- Language rule (also in the tail).
- Date line.

Shorten:

- Writing style (155 tokens): a compact version with three positive rules, for example
  "Answer directly; use lists or tables only when asked or clearly needed." Test whether
  the removed text changes answers (hypothesis: it does not for standard tier).
- Code execution (274) and Data (152): keep one rule per tool: "use code.run for exact
  arithmetic; read results before stating them". Move the MicroPython module list into the
  `code.run` description, where it is shown only when the tool is offered.
- Documents (200) and Project files (226): move the detailed read/offset rules into the
  tool descriptions (`documents.read`, `project.read_file` already say most of it).
- Charts (281): move the JSON key lists into the `chart.create` / `diagram.create`
  descriptions and keep the pointer (`VisualFormatting.POINTER`) only.

Move to on-demand skills (progressive disclosure, already supported by `skills.read`):

- Long procedures (web research sequence, data analysis steps, chart design choices),
  loaded when the task matches. The index line stays in the prompt (about 15 tokens each).

Drop for compact tier (hypothesis, to test):

- Writing-style paragraph, the "present contested positions" line, the emoji rule, the
  skills.create paragraph unless `skills.create` is offered.

Keep static for prefix reuse: everything in the system message. Dynamic items (date, the
user's personal instructions, master skill bodies) already sit in the system message or
the tail; the date changes once a day, which is acceptable. Note that master skill bodies
and personal instructions change the prefix when edited, which is expected.

Do not add: any new "do not" list. Where a prohibition is needed, phrase it as the
permitted action.

### 4.3 Security invariants (must hold for every profile)

- Prompts, skills, documents, search results and MCP servers cannot grant permissions.
  Profile selection is a rendering choice; it never changes `ToolBroker` policy, approval
  mode or tool availability.
- The master harness override remains a master-only setting. A profile never rewrites it.
- Untrusted spans (`PromptSpans.untrusted`) stay for personal instructions and skill text.

## 5. Rollout

| Step | Effort | Scope | Risk |
| --- | --- | --- | --- |
| 1. Measure on device: prefix token count per model via the existing count path and the Prefix warm-up log | S | Android, no behaviour change | none |
| 2. Add `general.size_label` to metadata selection and a profile selector (pure function, host tests) | S | core, gateway | low |
| 3. Harness variants as constants per tier, selected by profile; Custom keeps the master text | M | core, gateway NativePrompt | prefix signature changes once per model |
| 4. "Prompt used" inspector (web and phone), token count per block | M | web, android | UI only |
| 5. Evaluation harness (section 6) on host fixtures, then on device | M | tools/, androidTest | none |
| 6. Ablations, then tier defaults | L | per model | regression for current models |

Regression risks: current MiniCPM5 and Qwen3.5 behaviour was tuned against the harness text
(see `TurnTail.kt:8-9` and the model-stability contract). Any change needs the control run
first. Prefix invariance: `tools/prefix_invariance_checks.py` must still pass; a profile
change produces a new signature and a new prefix snapshot, so the first turn after a change
pays a full prefill (hypothesis: a one-time cost; measure it).

Only verifiable on the phone: prefill time per tier, time to first token, actual memory
cost of the prefix, the effect of thermal state on the tests, and whether the chosen
context leaves room for the answer.

## 6. Evaluation protocol

Goal: decide per tier whether the shorter prompt keeps quality, and by how much it saves
prefill tokens and time.

Control: the current harness and tool text (configuration A and D of section 2.3), per
model.

Task suite (fixed, versioned, no network):

- Instruction following: 30 tasks with checkable constraints (length, format, language,
  required words), IT and EN, counted by a script.
- Tool-call validity: 40 tasks where one tool call is needed, scored for protocol match
  (the parser accepts it), correct tool, required argument present and valid JSON or XML
  body. Include 10 tasks where no tool is needed (the model must answer directly).
- JSON validity: 20 extraction tasks, scored by parsing.
- Refusal and over-question rate: 20 tasks with a missing decisive detail (must ask once),
  20 with the detail present (must not ask), 10 with ordinary choices (must proceed).
  Counted by a script on the reply text and on `user.ask` calls.
- Answer always arrives: 20 hard reasoning prompts under each effort cap; success means a
  non-empty answer after the reasoning block is closed.
- Long-context recall: 10 needle tasks at 2k, 4k and 8k prompt lengths with the fact in
  the start, middle and end.
- Multilingual: the Italian and English subsets above, and 10 language-switch prompts
  (user writes Italian, expected Italian reply).
- Cost: prefix tokens, reply tokens, time to first token (TTFT), total time.

Controls and ablations:

- Control, then one block removed or shortened per run (harness paragraphs, tool
  protocol example, skills index rules, writing style, charts, documents).
- Full ablation only for blocks whose single removal changes a metric by more than the
  pre-set margin.

Confounders to fix or record: temperature and seed (use greedy decoding, `temperature 0`,
fixed seed); quantisation (one file per model, recorded checksum); thermal state (record
the thermal status before each run, pause at the app's existing threshold); context size
(fixed per tier); cache state (cold start per trial, or warm start recorded separately);
device (one phone, same APK). The existing thermal gate in the app is the reference;
`docs/model-stability.md` lists the pause rule.

Reproducibility: fixed task files under `tools/eval/` (new), results as JSON with the
prompt text hash, model checksum, APK hash and tokenizer version. Keep raw outputs.

Statistics: report counts per cell (n) and a 95 percent Wilson interval for each rate.
With n=40 a 0.90 pass rate has an interval of roughly 0.77 to 0.97, so differences under
about 0.15 need more tasks or repeated trials before any claim. Use paired comparison on the
same tasks (McNemar test) between control and variant. Report all failures, including
runner errors (the existing `docs/revision-16-stress.md` keeps them).

Reuse: the existing `tools/eval/tool_round.py`, `tool_round_cases.py`,
`long_tasks.py`, `checks.py` and the `BenchSmoke` and `ProtocolTokenSmoke` androidTests
are the starting points. Host-side scoring of the parser reuses
`ToolCallSegments`, `QwenXmlToolParser`, `MiniCpmToolParser` and `HermesJsonToolParser`.

## 7. Concrete first experiments (ranked by expected value, hypotheses)

1. On-device prefix count (no behaviour change). Hypothesis: the default master prefix is
   well above 2048 tokens on MiniCPM5 and Qwen3.5. Measure with the existing count path
   on the installed models. Value: decides whether the compact tier is needed at all for
   the current defaults.
2. Harness paragraph ablation on Qwen3.5 2B (installed), 40 instruction and 40 tool cases.
   Control versus harness without paragraphs 2, 3, 6, 9 (style, web, documents, skills).
   Metric: tool-call validity, instruction pass rate, prefix tokens. Hypothesis: removing
   style and documents text does not lower the scores.
3. Compact tier against control on a 0.6B model (Qwen3-0.6B was used for device smoke
   tests). Metric: JSON validity and tool-call validity; TTFT. Hypothesis: the compact tier
   loses tool-call validity on this size without the protocol example; test with and
   without the example to isolate.
4. Negation rewrite test: replace the "never"/"do not" rules with positive procedures, same
   content. Metric: rate of forbidden behaviour (e.g., claiming a file was saved, inventing
   a result). Hypothesis: positive form is at least as effective.
5. Over-question calibration: the clarification paragraph versus a one-line version.
   Metric: over-question rate on ordinary-choice tasks and miss rate on decisive-missing
   tasks. Hypothesis: the current text balances these; test before any change.
6. Thinking caps on the answer-always-arrives suite under the three effort levels, with
   and without the "for greetings, think in one or two sentences" line. Metric: empty
   answers and TTFT.
7. Bonsai 2B and MiniCPM5: protocol-example ablation, since their formats differ
   (`QWEN_XML` pinned for Bonsai, `MINICPM_XML` for MiniCPM5).
8. Larger models (Qwen3.5 4B class, Ternary Bonsai 4B when installed): run the rich-tier
   control only, to confirm the rich tier is not hurting them.

Models: on the phone according to `status record` and `docs/bonsai-2-2b.md`: Qwen3.5 2B,
Qwen3 0.6B (smoke tests), MiniCPM5 2.6B and 1B templates (fixtures), Ternary Bonsai 2B. A
Qwen3.5 4B class model and Ternary Bonsai 4B are proposed; the user is installing the latter.
Each model needs its checksum and quantisation recorded.

## 8. Open questions for the user

1. Is the master harness edited on most devices? If yes, profiles should be a suggestion
   the master applies, not a silent replacement.
2. Should the "Prompt used" inspector show block text or only block sizes?
3. Acceptable quality margin for the compact tier (for example, no drop larger than 5
   points on each suite) and whether a drop in writing style is acceptable on small models.
4. Which context size should the compact tier assume on a phone with limited RAM?
5. Confirm the Qwen3.5 tokenizer copy used by the proxy. Two merges in
   `build/x10/draft-model/hf/Qwen3.5-2B/tokenizer.json` reference tokens absent from its
   vocabulary (`ĠCla`+`ude`, `Cla`+`ude`); the file may have been edited. Counts in this
   document use a copy with those merges dropped.
6. Whether `build/models-src/qwen35-2b-hf/tokenizer.json` (same problem) should be
   regenerated from the official source.

## 9. Method notes and limits

- Scripts used for measurement are in the session scratchpad (`measure.py`, `kx.py`,
  `blocks.py`, `fixE.py`), not in the repository. The Kotlin literal parser reads the
  working tree; values for templated constants were substituted with the values the code
  produces for a default master chat (`TurnTail.LANGUAGE`, `listing()` = javascript,
  python). Tool schemas are approximations (see 2.3).
- Not measured: MiniCPM5 token counts (no vocabulary on host); on-device counts; prefill
  time per token for each tier; effect on answer quality of any change.
- No benchmark numbers from outside this repository are used. The research figures in
  section 3 are reported from abstracts and search excerpts and are not verified in full.

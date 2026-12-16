# System prompt plan for small and quantised models

Part 2 (proposal, rollout, evaluation, experiments, questions): `docs/system-prompt-plan-proposal.md`.

Status: study and proposal. No code was changed and no phone test was run. Every
performance or quality statement below is a **hypothesis** unless it is marked as
measured in this repository. Token counts are measured on the host (see Method);
on-device counts are still needed.

## Status (host only, not run on the device)

Changed and verified on the host (`compile_workspace`, the full Kotlin host list with 0 failed, `check-web.sh`, `source_limits.py`, `tool_choice_eval.py --self-check`, `assembleDebug`, prepublish scan with 0 unallowed and 0 stale):

- The web.search, web.fetch and user.ask descriptions are the proposed texts in `tools/tool-choice-cases.json`; `ToolChoiceSchemaChecks` keeps the Kotlin copy equal to the JSON.
- One decision rubric (`DeliberationGuidance.decisionRubric`) replaces the web paragraph and CLARIFICATION. Conflicting search, ask and language rules were removed from the identity text, the preset text and the writing style; the reply language is set only by the turn tail.
- Capability blocks (`HarnessBlocks`) are included only when their tools are offered. Tool limits (code.run, data.csv, chart and diagram, project.write_file) moved into the tool descriptions, which are sent only with the tool.
- The chat prefix kind is exactly the set skills.read and user.ask. Any other set has its own kind, and the signature version is 4, so an earlier snapshot is never reused for the new text.
- Per-turn tail hints (`TurnHints`): a URL in the latest message with web.fetch offered, and an announcement when web search and page reading are both off.
- user.ask leaves the offered tools after one question in a run (`UserQuestion.offeredAfter`).
- Each generation logs `Generation turn=... tools=...` with tool names only.

Measured prompt sizes, default chat system text (offered: skills.read, user.ask; host estimate with `FixedPrompt.estimate`, 3.5 characters per token; tool schemas not included):

| Case | Before (HEAD) | After |
| --- | --- | --- |
| Default chat | 11,110 characters, about 3,174 tokens | 2,985 characters, about 893 tokens |
| Web on | not measured | 3,368 characters, about 1,003 tokens |
| Code on | not measured | 3,227 characters, about 962 tokens |

The default chat is above the ~800-token target. The decision rubric is fixed user text of about 950 characters, and the response-formatting pointer (about 380 characters) is kept because it is the only fenced-chart rule when no chart tool is offered.

Known limits: a master's saved custom harness is sent as saved, so it drops the rubric and the capability gating until it is reset to the default. The on-device token counts and the first-action behaviour are not measured yet; they need the device model and `tools/tool_choice_eval.py --live`.

## 1. Recommendation

1. Keep the static system prefix byte-stable and short for each model class, and
   move task-specific rules out of it: into the tool descriptions, into skills read on
   demand, or into the per-turn tail.
2. Select a **prompt profile** automatically from GGUF metadata and the pinned chat
   template, with three budget tiers (compact, standard, rich). The master can always
   override it. The profile is shown to the user in a "Prompt used" inspector.
3. Before changing any text, run the evaluation protocol (`system-prompt-plan-proposal.md`, section 6) against the
   current prompt as control. Do not ship a shorter prompt on the strength of the
   token numbers alone.

The largest single cost is the harness text (`NodeInstructions.HARNESS`, about 1.9k of
the roughly 2.4k system tokens in the default master chat, measured with a proxy
tokenizer). It is also the first thing a small model has to honour, so it is the first
candidate for compaction.

## 2. Current implementation

### 2.1 Assembly

The system message is built in `NativePrompt.init` (`gateway/src/main/kotlin/nodellm/gateway/NativePrompt.kt:38-47`):

```
harness  ->  preset (skipped when it equals NodeInstructions.DEFAULT)  ->  NowContext date line
         ->  ActionGuidance.TEXT  ->  personal instructions (untrusted span)
         ->  DeliberationGuidance.stable(canAsk)  ->  ResponseFormatting.CONTEXT (+ VisualFormatting.POINTER)
         ->  skillContext (untrusted span)
```

`skillContext` itself is built from three sources:

- Master skills: `SkillLibrary.context()` (`core/src/main/kotlin/nodellm/core/SkillLibrary.kt:53-54`), at most 1536 characters of enabled text (`SkillLibrary.kt:21`, `:42`).
- Skill index: `BuiltinSkills.index()` (`gateway/src/main/kotlin/nodellm/gateway/BuiltinSkills.kt:50-53`), one line per visible skill, descriptions cut to 60 characters (`:56-57`). No packaged guides are shipped; the index holds only learned and shared skills.
- Tool protocol text: `ToolCallInstructions.apply` (`gateway/src/main/kotlin/nodellm/gateway/ToolCallInstructions.kt:58-65`), which appends the protocol text, the `code.run` rule (`:21-23`), and format examples. The whole `skillContext` is capped at 16,384 characters (`:62-64`).

Per-turn material is kept out of the system message so the prefix stays cacheable:

- Effort guidance, language rule and the clock note go into the latest user turn (`core/src/main/kotlin/nodellm/core/TurnTail.kt:18-22`, `NativePrompt.kt:81-84`).
- Work project notes (file list, `ProjectTree.GUIDE`, `project instructions file` memory) go into `turnNotes`, which is rendered in the latest turn (`gateway/.../ProjectWriteTool.kt:33-38`, `NativePrompt.kt:73`).

Harness override: the master can replace the harness on the phone. It is stored under
the preference `harness-prompt` (`android/.../AndroidNodeControl.kt:103-104`, loaded in
`NodeRuntime.kt:134`, used by `NativeBackend.kt:16`). A prompt profile must not silently
overwrite a master-saved harness.

### 2.2 File and line of each prompt block

| Block | Source | Lines | Where it lands |
| --- | --- | --- | --- |
| Harness, 10 paragraphs (identity, writing, web, code, data, documents, charts, project memory, skills, skills.create) | `core/src/main/kotlin/nodellm/core/NodeInstructions.kt` | 8-17 (`HARNESS`); legacy/default 5-6 | system, always first |
| Date line: current date, weekday, zone, and the format sentence (user's language, 24h, zone only if it matters, ISO only in code or if asked) | `core/.../NowContext.kt` | 15 (`FORMAT_GUIDANCE`), 16-19 (`systemLine`) | system |
| Turn time note: node-local time, zone, UTC offset and UTC time (`The node's local time is HH:MM (zone, UTC+hh:mm; UTC HH:MM).`) | `core/.../NowContext.kt` | 21-25 (`turnNote`) | user turn tail |
| Language and no-claims rule | `core/.../ActionGuidance.kt` | 5-7 | system |
| Stable guidance (autonomy, clarification, user.ask) | `core/.../DeliberationGuidance.kt` | 9-11 (`CLARIFICATION`), 21-25 (`stable`) | system |
| Effort depth sentences | `core/.../DeliberationGuidance.kt` | 13-20 (`depth`) | user turn tail (`TurnTail.kt:18`) |
| Formatting and LaTeX rules | `core/.../ResponseFormatting.kt` | 5-7 | system |
| Chart/diagram pointer | `core/.../VisualFormatting.kt` | 28-31 (`POINTER`); drawing hint 17-25 | system; hint only on a drawing request, user turn |
| Tool protocol text, MiniCPM / Qwen / Hermes variants | `gateway/.../ToolCallInstructions.kt` | 9-19 | system (inside skillContext) |
| `code.run` execution rule | `gateway/.../ToolCallInstructions.kt` | 21-23 | system, only when a code tool is offered |
| Generic protocol (tool list written as text) | `gateway/.../ToolCallInstructions.kt` | 26-30 | system, only for templates without a known format |
| Skills index and skills.read rule | `gateway/.../BuiltinSkills.kt` | 50-53 (`index`), 82 (`LISTED=16`), 85-88 (schemas) | system |
| Master skill bodies | `core/.../SkillLibrary.kt` | 53-54 | system |
| Personal instructions and profile | `gateway/.../PersonalProfile.kt` | 39-44 | system, untrusted span |
| Work context rule | `gateway/.../ProjectWriteTool.kt` | 25 (`CONTEXT`), 33-38 | system |
| Project file list and memory guides | `gateway/.../ProjectTree.kt:17`, `gateway/.../ProjectMemory.kt` | ProjectTree 17; ProjectMemory 16-22 (guides), 25-40 (context) | user turn (turnNotes) |
| Default tools of a master chat | `gateway/.../DefaultChatTools.kt` | 16, 34 | schema block |
| Tool schemas (catalog) | `gateway/.../ModelToolCatalog.kt` | 22-28 | schema block |
| Turn class and tool ban | `core/.../TurnComplexity.kt` | 32-38, 69 | decides which tail applies |
| Reasoning caps | `core/.../ReasoningBudget.kt` | 11-12 | sampling, not prompt |
| Protocol detection (pinned hashes, markers) | `core/.../ModelTools.kt` 32-40, 60-80; `core/.../ToolTemplateClassifier.kt` 20-43 | | chooses the protocol text |
| Minimum automatic context | `core/.../AutomaticLimits.kt` | 11 (`MINIMUM_CONTEXT = 2048`) | budget |

Model metadata read today: `core/.../GgufMetadata.kt:20-26` selects architecture,
name, file type, the chat template, block count, embedding length, context length and
attention widths. `general.size_label` (parameter count) is not read, and
`ModelDescriptor.fromMetadata` (`core/.../ModelDescriptor.kt:71-84`) does not expose it.
The profile selector would have to add it.

### 2.3 Measured prompt sizes

Method: text extracted from the Kotlin sources for the current working tree (literal
parser in the scratchpad, not in the repo). Chat templates rendered with the repository's
pinned fixtures (`native/template-tests/fixtures/qwen3.5-2b.json`,
`minicpm5-2b.json`), with jinja2. Tokens counted with a **proxy** tokenizer: the Qwen3.5
2B `tokenizer.json` found in `build/x10/draft-model/hf/Qwen3.5-2B/`. Two BPE merges that
reference tokens missing from that copy's vocabulary were dropped in a scratchpad copy;
they affect only the word "Claude". The MiniCPM5 vocabulary is not present on the host,
so MiniCPM token counts are not given; the rendered character counts are exact for the
template. Tool schemas were rebuilt from their description literals, so tool tokens
are approximate (about 10-20 percent).

| Configuration | System chars | System tokens | Tool-block tokens | Total prefix tokens (Qwen3.5 template, proxy) |
| --- | ---: | ---: | ---: | ---: |
| A. Default master chat, no learned skills (skills.read, user.ask) | 11,376 | 2,401 | 407 | 2,821 |
| B. A + one learned skill (body and index) | 12,381 | 2,620 | 407 | 3,040 |
| C. A + 16 learned skills at the 1536-character budget | 13,937 | 3,067 | 407 | 3,487 |
| D. Chat with all composer tools and code.run (+ skills.create, web, chart, diagram) | 11,613 | 2,449 | 1,163 | 3,625 |
| E. Work, project tools and code.run; project guides in the turn tail | 11,896 | 2,520 | 1,368 | 3,888 |
| F. E + mcp.tools and mcp.call | 11,896 | 2,520 | ~1,590 | ~4,110 (estimated) |
| G. Model without tools (no tool block) | 10,908 | 2,302 | 0 | 2,315 |

Same configurations rendered with the MiniCPM5 template (characters, exact for the
template; tokens are not given because the vocabulary is absent):

| Configuration | Rendered prefix characters |
| --- | ---: |
| A | 12,950 |
| D | 16,191 |
| F (earlier layout, with Work guides in the system part) | 18,423 |

Per-block cost (proxy tokens, harness paragraphs in order):

| Harness paragraph | Lines | Chars | Tokens |
| --- | --- | ---: | ---: |
| Identity, honesty, untrusted data, ask rule | 8 | 1,275 | 250 |
| Writing style | 9 | 773 | 155 |
| Web research | 10 | 867 | 172 |
| Code execution | 11 | 1,159 | 274 |
| Data and CSV | 12 | 682 | 152 |
| Documents | 13 | 1,048 | 200 |
| Charts and diagrams | 14 | 1,294 | 281 |
| Project files and memory | 15 | 1,097 | 226 |
| Skills index rules | 16 | 826 | 167 |
| skills.create | 17 | 221 | 43 |
| Sum of paragraphs | | 9,242 | 1,920 (whole text 1,929) |

Other blocks (proxy tokens): date line 32; language and no-claims 9; stable guidance
(`STABLE_ASK`) 156; `CLARIFICATION` 73; formatting plus chart pointer 167; MiniCPM tool
protocol 98; Qwen protocol 78; Work rule 118; Work guides 46 + 52; `code.run` note 47;
per-turn language tail 12. A 4000-character `project instructions file` memory file costs about 852
tokens per turn (user turn, English text).

Tool schemas (proxy tokens, approximate): skills.read ~84, user.ask ~124,
skills.create ~130, web.search ~93, web.fetch ~127, chart.create ~109, diagram.create
~101, code.run ~190 (the real schema depends on the enabled languages), project.write_file
~110, project.read_file ~124, project.edit_file ~127, project.move_file ~156,
project.list_files ~150, project.delete_file ~84, mcp.tools ~79, mcp.call ~137.

### 2.4 What this means for a small model

- Default master chat, measured: about 2.4k system tokens, about 2.8k with the two always-on
  tools. The automatic minimum context is 2048 (`AutomaticLimits.kt:11`), so the
  default prompt alone exceeds the smallest automatic window. The older "about 560
  tokens" figure in `status record:246` predates the current harness. The `docs/prompt-cache.md`
  figure of about 1331 tokens for MiniCPM5 also predates it. The current size needs an
  on-device count: `FixedPromptEstimate.kt:22-39` already counts the real prefix through the
  loaded model when it is idle, and that count is the number to record.
- Harness share: about two thirds of the system text. For a 0.6B to 2B model that is
  most of the attention budget spent on rules the model must read before every turn.
- Repetition of the same rule in several places: "untrusted" appears in the harness,
  `ToolCallInstructions`, `ProjectMemory` and `PromptSpans`; "ask only when" appears in
  the harness and in `DeliberationGuidance`; the language rule appears in `ActionGuidance`,
  `TurnTail` and the effort depth text. The repetition is deliberate for MiniCPM5 (see
  `TurnTail.kt:8-9`), but its necessity for small models is untested.
- Negative lists: the harness is largely a list of "never"/"do not" rules. Recent
  preprints (section 3) report that negative instructions can make the named behaviour
  more likely in small models. This is a hypothesis for this app until tested.
- Generic protocol: for an unknown template, the whole tool list is written into the
  system text (`ToolCallInstructions.kt:26-30`), so the tool cost is paid twice and in
  prose.
- The Work path already moves the file list and memory into the user turn, which keeps the
  prefix stable. Good pattern; keep it.

## 3. Research (cited)

Prompt structure and instruction load:

- Instruction following degrades as the number of instructions rises: ManyIFEval
  (arXiv 2509.21051, https://arxiv.org/html/2509.21051v1), WildIFEval (arXiv 2503.06573,
  https://arxiv.org/html/2503.06573v1), and "Instruction Capacity" (arXiv 2610.36095,
  https://arxiv.org/pdf/2610.36095), which also reports an effect of instruction position.
  Preprints, not peer reviewed; the breakpoints depend on model and benchmark.
- Position effects: "Lost in the Middle" (Liu et al., TACL 2024,
  https://aclanthology.org/2024.tacl-1.9/) reports lower use of information placed in the
  middle of long contexts. This supports keeping the rules first and the retrieved material
  last. Measured in a different setting, so a hypothesis here.
- Negated instructions: "Can LLMs Truly Understand Prompts? negated prompts" (arXiv
  2209.12711, https://arxiv.org/pdf/2209.12711) and "Don't Think of the White Bear" (arXiv
  2511.12381, https://arxiv.org/pdf/2511.12381v1) report that negation is often ignored or
  rebounds, across models of several sizes. Semantic Gravity Wells (arXiv 2601.08070,
  https://arxiv.org/html/2601.08070v1) tests Qwen2.5-7B only. A small-agent preprint (arXiv
  2608.23651, https://arxiv.org/pdf/2608.23651) reports that "do not repeat" did not help.
  Conclusion for the plan: rewrite prohibitions as positive procedures where possible.

Tool calls and formats:

- Qwen's documentation recommends Hermes-style tool use for Qwen3, declares tools as
  JSON `function` objects, and says thinking is on by default and can be switched off with
  `enable_thinking: False` (https://qwen.readthedocs.io/en/latest/framework/function_call.html).
  The docs also warn that function calling is prompt-based and that malformed calls must be
  handled defensively. Community templates for later Qwen models use an XML-like
  `<function=...><parameter=...>` body inside `<tool_call>`, which matches the repo's
  `QwenXmlToolParser`; the format is not uniform across templates, so detection by
  pinned template hash is the right design.
- llama.cpp server: `grammar` and `json_schema` request fields for grammar-constrained
  sampling; `--jinja` is enabled by default and `--chat-template` can override the template
  from metadata (https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).
  The GBNF guide describes the grammar format (https://raw.github.com/ggerganov/llama.cpp/master/./grammars/README.md).
  Open issues report grammar build failures for large tool sets and large `maxLength`
  (ggml-org/llama.cpp issues 25923 and 25895, found via search, not verified on a build).
- Repo state: `ToolCallGrammar.kt`, `ToolCallGrammarXml.kt` and `ToolCallGrammarJson.kt`
  already constrain calls per protocol, and `NoToolCallGrammar.kt` bans call openings on
  short turns. The prompt does not need to carry the full format contract when the grammar
  enforces it, but the grammar is only active during the call region, so the prose
  instruction is still needed for the model to choose to call.

Prompt cache:

- llama.cpp `cache_prompt` defaults to true and reuses the KV cache of a previous request;
  the README warns that this can make results nondeterministic. `--cache-reuse` (default 0,
  disabled) shifts and reuses a cached chunk when the prefix differs. Source: the server
  README above. Implication: the byte-stable system prefix is worth keeping, and the
  evaluation must fix the cache state (system-prompt-plan-proposal.md, section 6).

Thinking control:

- Budget forcing (s1, arXiv 2501.19393, https://arxiv.org/abs/2501.19393) closes the
  thinking block at a token limit and appends "Wait" to extend it. The repo already caps
  reasoning per effort (`ReasoningBudget.kt:11-12`) and forces an answer; the paper supports
  the idea of hard caps. The paper's gains are for a 32B model trained on its own data.

Product references (defaults, read for comparison only):

- Unsloth Studio documents web search with more than 25 tool calls allowed, code execution
  in a sandbox, MCP servers, and a user-editable system prompt. The search did not find a
  default system prompt text; no claim is made about its contents
  (https://unsloth.ai/docs/get-started/unsloth-studio).
- Open WebUI and LM Studio were not searched in depth in this pass; treat their default
  prompts as unverified.


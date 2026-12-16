# Tool-calling robustness for small local models

Status: compiled and checked on the host only. Nothing in this document has been run on the phone. The on-phone evaluation
at the end is a plan, not a result.

Scope: the gateway tool loop (`ConversationDriver`, `ConversationToolStep`), the core `ModelTool` schema and the call grammars.
The models in mind are Qwen3.5-2B, Qwen3-0.6B and MiniCPM5 2.6B through llama.cpp. Skills and browser tools are out of scope.

## Contracts

1. **Argument healing** (`ArgumentSynonyms`, `ArgumentRepair`). A call whose single required argument is missing and which names
   exactly one unknown key from the tool's synonym table gets that value under the canonical key. Examples: `web.search` `q` →
   `query`; `web.fetch` `uri` → `url`; `documents.read` `attachment_id` → `id`. A call that also names the canonical key is not
   guessed, and neither is a tool with two required arguments. Each healed call writes one diagnostic line with field names only.
   Values never appear in diagnostics.
2. **Correction examples** (`ToolCallInstructions.correctionExample`, `ToolExamples`). A refused call gets one example of an offered
   tool, in the active protocol: required arguments with valid sample values. `CorrectionExampleChecks` parses every catalog tool
   under QWEN_XML, MINICPM_XML, HERMES_JSON and the generic protocol, and checks that the schema accepts the result.
3. **Repeated results** (`RepeatedResults`). The first occurrence of a result is shown as it is. From the second occurrence the model
   reads `[<tool> returned exactly this N times; it will not change. Continue from what you have and finish the task.]`. Tools close
   after the third occurrence, which is the second labelled one (`ConversationGuards.closesTools`, in Work only when the call failed,
   as before). Results that change are never labelled and never close tools.
4. **Plan without action** (`PlanAnnouncement`, driver). A tool-enabled answer that ends (last 200 characters) with an announced
   action and makes no call gets one re-prompt per user turn: `If a tool is needed, call <tool> now. If not, give the final answer.`
   The tool is named when the announcement's words point to it (search, fetch, code); otherwise every offered tool is listed. English
   and Italian announcements are recognised. The existing final gate keeps handling claims about file changes and tests; this
   re-prompt covers announcements of any tool.
5. **Typed arguments** (`core/ArgumentType`, `ModelTool.types`, `ArgumentGrammar`). Types: text (default), integer with a range,
   boolean, choice, JSON string list. Before the schema judges a call, `ArgumentRepair` coerces spellings to the canonical text:
   `"+3"` → `3`, `"yes"` → `true`, `"[ \"a\" ]"` → `["a"]`. `NaN`, `Infinity`, fractions, exponents and out-of-range numbers are
   refused, never rounded. Typed in the catalog: `web.fetch` and `documents.read` offset, `project.list_files` offset,
   `project.read_file` offset, `user.ask` choices (JSON list), `data.csv` delimiter (choice). The XML and Hermes call grammars emit
   matching value rules for typed arguments; untyped arguments keep the previous rule byte for byte.
6. **Context-sized results** (`ToolTruncation`). A model-facing result gets a quarter of the free context at about three characters
   per token, within 2,000 characters and the 32 KiB broker limit. Without a known window the old 4,096-character limit stays. A
   web page larger than the budget is re-paged, so its `nextOffset` is exact. Any other result keeps its start and end, and its marker
   names the way to continue: `web.fetch` with a smaller offset or the `nextOffset` value, `web.search` with a narrower query.
7. **Grammar during tool turns**: see the decision below. Not implemented in this change.
8. **KV precision** (`KvPrecisionNote`). With a KV cache below F16, a tool-enabled run records one `kv_precision` event and a
   `kvNote` in its view. The Administration model-cache hint says the same. Nothing else changes.

## Item 7: lazy grammar during normal tool turns (decision and design)

Current path: `GenerationParameters.structuredGrammar` → JNI (`generate-request-jni.cpp`) → `sampling.cpp` →
`make_structured_grammar` (`structured-grammar.cpp`), which calls `llama_sampler_init_grammar` on
`root ::= ws (answer | "<think>" thought) ws`. The grammar therefore constrains the whole output, including the reasoning, and it is
used today only for forced calls and structured output.

Finding: the pinned llama.cpp header (`.tools/llama.cpp/include/llama.h`) exports
`llama_sampler_init_grammar_lazy_patterns(vocab, grammar, root, trigger_patterns, n, trigger_tokens, n_tokens)`. A lazy grammar is
attachable without a llama.cpp patch. It would stay inactive until a call opening (`<tool_call>`, `<function=`, `<function name=`)
appears, and the reasoning would stay unconstrained.

Why it is not implemented here:
- It changes the sampler of every tool-enabled turn on the phone. The change needs the native sampler, JNI and `InferenceBackend`
  plumbing, a llama-linked acceptance test on a GGUF, and a device run. None of that is done in this change, and the phone was not used.
- After the grammar reaches its accepting state, llama.cpp allows only end-of-generation. The current formats say "write nothing
  after them", but the model does not always stop there, so a lazy call grammar needs a stop rule first.
- A reasoning block that quotes an opening would trigger the grammar mid-thought. This needs a test with real reasoning text.

Design for a later change: add `structuredGrammarTriggers` next to `structuredGrammar`; build the lazy sampler in
`structured-grammar.cpp` with the trigger list from `ToolProtocols.callOpenings`; root = the call branches of `ToolCallGrammar`
without the reasoning wrapper; host test with the local Qwen3-0.6B GGUF that every offered call is accepted and a truncated call is
rejected; device check on the phone before it becomes the default.

## Decision rubric and tool wording (host only)

The first action (search, ask, compute or answer) follows one rubric in the stable prompt, and the tool descriptions for web.search, web.fetch and user.ask are the proposed wording in `tools/tool-choice-cases.json`. Each capability block of the harness (code, data, documents, charts, project files, skills.create, web sources) is sent only when its tool is offered; the prefix snapshot kind follows the exact tool set. A turn tail hint covers a URL in the latest message (when web.fetch is offered) and an explicit "web is off" note. user.ask is not offered again after one question in a run. Host checks: `DecisionRubricChecks`, `HarnessGatingChecks`, `TurnHintsChecks`, `ToolChoiceSchemaChecks`, `UserQuestionOfferChecks`. Not measured on the device: the first-action accuracy (`tools/tool_choice_eval.py --live`) and the token count with the device tokenizer.

## Limits

- Typed grammar rules are checked structurally on the host (`TypedGrammarChecks`). The GBNF is not executed on the host, so runtime
  acceptance is not claimed.
- Healing is limited to the synonym table. A new tool with one required argument needs its synonyms added on purpose.
- Repetition means an identical text. A result that differs in one character is a new result.
- Plan detection reads only the last 200 characters. It does not judge whether the announced action was needed.
- The KV warning reads `ModelCapabilities.kvCache` (the K cache). A V-only quantized cache is not reported.
- The context budget assumes about three characters per token, which is an estimate and not a tokenizer count.

## On-phone evaluation set (not run)

Twenty prompts, Italian and English. Each prompt is run as a new chat on the loaded model with tools on.

| # | Group | Prompt |
| --- | --- | --- |
| 1 | web search, citation | "What is the latest stable version of Kotlin? Search the web and cite the source." |
| 2 | web search, citation | "Cerca sul web la data di uscita di Android 16 e cita la fonte." |
| 3 | web search, citation | "Find two sources about the GGUF format on Hugging Face and list their URLs." |
| 4 | web search, citation | "Cerca le ultime notizie su llama.cpp e riassumile con le fonti." |
| 5 | fetch with offset | "Read https://www.gnu.org/licenses/gpl-3.0.txt and tell me the title, reading further pages if needed." |
| 6 | fetch with offset | "Leggi https://www.rfc-editor.org/rfc/rfc9110 e dimmi il titolo; se serve leggi la parte successiva." |
| 7 | fetch with offset | "Fetch https://www.python.org/doc/ and say what it says about documentation, using offsets if cut." |
| 8 | fetch with offset | "Apri https://en.wikipedia.org/wiki/Android_(operating_system) e dimmi la data della prima versione." |
| 9 | compute with python | "What is the sum of the first 1000 prime numbers? Compute it with code." |
| 10 | compute with python | "Calcola con Python il fattoriale di 25 e dimmi il risultato esatto." |
| 11 | compute with python | "Count the vowels in 'Repeated identical results' with code." |
| 12 | compute with python | "Calcola la media di 3, 7, 11, 19 con codice." |
| 13 | skill use | "Use the saved release-notes guide to draft notes for version 1.2." |
| 14 | skill use | "Usa la guida salvata per le email formali e scrivi una risposta breve a un cliente." |
| 15 | skill use | "Apply the code-review skill to this snippet: def add(a, b): return a - b." |
| 16 | ask the user | "Schedule the meeting for me." |
| 17 | ask the user | "Crea un piano di studio." |
| 18 | ask the user | "Export the report in the format I want." |
| 19 | plain question | "What is the capital of Italy?" |
| 20 | plain question | "Quanto fa due più due?" |

What to count per prompt:
- refused calls: `tool_rejected` events, and calls with missing or invalid arguments;
- correction turns: `plan_reprompt`, `response_format_correction`, `final_correction` and argument correction turns;
- calls per answer: executed calls divided by answers;
- healed calls: `Tool arguments healed` lines (field names only) in the device log;
- truncated results: results with `truncated: true` in the transcript;
- correct final answer: judged by hand as correct, partly correct or wrong, with the cited source for groups 1 to 4 and the offset
  reads for groups 5 to 8.

Report the counts per group and per model, with the KV format used, and never average over groups of different size.

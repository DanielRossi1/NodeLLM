# Recovered questions and preserved assistant text

A live model response can contain a question and three suggestions without a
native `user.ask` call. The existing recovery parser can turn that response into
a policy-bound question. Recovery does not grant permissions or bypass owner
checks, token limits, cancellation or the one-question limit.

V25 preserves the parser-visible text of that response as the run output and as
an assistant message. A separate assistant message carries the synthetic call in
the model's actual tool protocol. The following answer is appended to the
preserved text. Cancellation and failure retain the available text, including in
the stored snapshot. Explicit native calls keep their original behavior.
Reasoning remains separate: raw prefilled reasoning is not inserted as visible
prose or an additional assistant-history message.

During the next model turn, the client displays preserved text followed by the
live partial answer. Explicit and prefilled reasoning are separated before this
concatenation and kept in the existing bounded reasoning view. Terminal output
takes precedence over stale partial text. A typed `toolReasoningPrefilled`
message flag preserves the intrinsic format across history reloads; it is only
display metadata and never a generation setting or execution permission. Legacy
messages lacking that flag conservatively keep ambiguous live text in the
reasoning view until completion.
A requested visual is still validated against the final answer itself; a
preserved prefix cannot turn a missing visual into a successful result.

Every numbered option participates in cardinality validation. Exactly ordered
1/2/3 remains eligible; a fourth entry, including a large or padded number,
cannot be silently ignored. Existing explicit JSON and missing-data fallback
rules otherwise remain unchanged.

This change preserves text; it does not establish the intent of arbitrary
prose. A factual list followed by a courtesy question can still be misclassified
by the legacy recovery parser. Separate classification drafts remain
unapproved. Preserving the original menu also repeats some information beside
the question card; real UI review remains necessary.

The added assistant message and preserved content increase the real prompt
history. Context and output budgets, model selection, presets, schema and node
policy are unchanged; no speed, memory or model-quality improvement is claimed.
Private-candidate, production-suite/build and device reports are retained
separately. Their scopes must not be combined into a general model-quality claim.
See [verification scope](verification.md).

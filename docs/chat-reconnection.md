# Reconnecting interrupted requests

A temporary status-read failure can occur after the node has accepted a request.
When the request ID has been attached to the message and its history snapshot
has been acknowledged, the browser keeps that request available on the node.
Reopening the saved chat reads the same request. It never sends the prompt again.

The saved ID does not grant access: each read still uses the captured client
identity and the node checks ownership. Unknown admission outcomes keep their
correlation record and use receipt lookup; there is no repeated admission POST.

History disabled, a failed or unacknowledged save, and definitive client errors
retain the existing cancellation path. An existing saved chat ID alone is not
proof that the current request can be recovered. A cancellation whose reply was
lost remains unconfirmed; the UI does not pretend that the node stopped it.

Confirmed cancelled, interrupted, failed or missing conversation runs become
inert. Reopening does not repeatedly follow a known terminal run or reuse it as
the previous run. Available partial text, reasoning and context metadata remain
in the saved message. With history disabled, older saved correlation records can
still require one terminal read on a later reopen; no new text is persisted.

Partial run output uses the existing safe Markdown, code and formula rendering.
Code copying retains its original source. Unfinished reasoning stays separate
and is marked interrupted. Ordinary diagnostic errors remain literal text.
Rendering does not execute HTML, submit a request, continue generation or grant
tool approval. These changes do not reconstruct output absent from the node's
retained response or guarantee transport, storage or process durability.

Host tests use synthetic fetch and isolated browser modules. Local browser
layout evidence, Android checks and real model quality remain separate scopes.
See [verification](verification.md) and [question recovery](question-recovery.md).

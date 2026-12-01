# Model tool settings and isolated previews (17 October)

P19 UI work follows the contracts in [model-tools-plan.md](model-tools-plan.md).
Design stays with the existing mineral/petrol palette: light #eff4f1/#fffdf6,
text #173330, action #00645b; dark #111e20/#8addcb. Bricolage headings and system
controls, left aligned settings rows, one entry per existing Profile/Administration
section. No additional dashboard, decoration or duplicated chat controls.

Profile → Data controls contains an owner-private Document library. Upload uses
existing attachment preparation, adds only READY document text, then removes only
its own temporary attachment. The library keeps its independent text copy until
explicit removal, including with history off. This is lexical search, not semantic
RAG. Unknown add outcomes prompt a refresh rather than an automatic second POST.

Administration → Configuration → MCP servers provides create/list/enable/remove,
write-only token replacement/removal, explicit tool refresh and per-tool availability.
Server names/descriptions are text only. Credentials never enter storage, labels,
URLs or status messages; fields are cleared after capture and unmount. All requests
use the captured authenticated client. New sections preserve existing node policy.

Administration → Skills now labels node guides as installed with the app or created
by the model. View fetches `/api/admin/skills/node/{name}` and displays plain text;
Hide collapses it without another request. Only `source === "model"` has Delete,
with explicit confirmation and a refreshed list. Unknown origins have no Delete.
Refresh skills also discovers newly created guides and checks uncertain removals;
the existing custom-guide editor remains separate. Late responses after unmount
or list replacement are discarded. No rendering of guide HTML or tool execution.

HTML code remains inert until Run preview. A sandboxed iframe with only allow-scripts
loads a dedicated local document. Its response CSP allows inline scripts/styles and
data images, denies connections, workers, objects, forms, nested frames and base URLs,
and applies CSP sandbox without same-origin. The parent page restricts frame-src to
self, including navigation of the existing preview frame. No credentials, native
ports or app state are passed. Inline source is delivered once via postMessage to
that frame; the receiver checks the parent WindowProxy and a bounded message type.
Stop removes the frame. 32,768 source characters is a content limit, not a CPU limit:
active HTML can stall a browser and should only be run when trusted. No performance
or process isolation guarantee is made.

Implementation, host fixtures, combined build and target evidence are separate scopes.

Private validation: build/model-tools-ui/validation.json PASS for mock API contracts
and real Firefox157.0.1 CSP behavior. Actual innerWidth320 and1024 asserted;
screenshots reviewed. New native-port regression rejects a child-window handshake
before either bootstrap or fallback; genuine null-source delivery, existing request/
push/appearance/history channel tests PASS. Source/asset routes PASS. Android
adapters, combined backend behavior and real target execution require separate combined-build and target evidence.
The first runner failed serializing undefined; the correction affected only tests.
The window-size request for 320 px produced 500 px; only the BiDi probe proves 320 px.

Follow-up evidence in `build/model-tools-followup/`: node-guide JS regression and
Firefox157.0.1 private API fixture PASS, real320light/1024dark and screenshots
reviewed, confirmed model-only deletion, literal body and failure recovery. Upload
regression reproduced cancellation after the last chunk still committing preparation
and cancellation during the polling delay still sending a GET. The shared uploader
now checks both boundaries and rejects invalid chunk sizes before PUT;14 focused
native/LAN fixture cases PASS. The first staged run lacked ESM package metadata;
that setup failure is retained, followed by the corrected fixture PASS. Static
asset routes/source limits PASS. Combined build, installed behavior and preservation
require separate evidence; these checks do not establish Android/P19 PASS.

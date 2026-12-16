# Plugins plan, part 3: MCP, UX and roadmap

Part of [plugins-plan.md](plugins-plan.md). Evidence labels as in that file. Section numbers are kept.

## 6. (b) MCP as a content type, and improvements

### 6.1 Where MCP fits

A package's `mcpServers` entries are templates: display name, HTTPS endpoint, default
state (off), optional tool hints (untrusted). Creating a server is a master action.
The master types the token; it goes to `SecretVault`, never into the package. Templates
with a bearer token must use HTTPS or loopback, which `McpEndpoint` already enforces.

Transport in v1: Streamable HTTP only. stdio and in-app stdio-like processes are out
(section 3.3). OAuth is phase P5.

### 6.2 Improvements to the current integration

| # | Item | Current | Proposal | Effort | Evidence |
| --- | --- | --- | --- | --- | --- |
| 1 | New servers start disabled | `add()` sets `enabled = true` | Start disabled; master reviews the tool list, then enables | S | [C] `McpServers.add`; [D] tools spec "human in the loop" |
| 2 | Negative cache | Failures not cached; each `mcp.tools` re-dials | 60 s backoff per server after a failure; report "unreachable" in status | S | [C] `tools()`, `extrasOf()` |
| 3 | Resources and prompts | Listed, not readable | `mcp.read` tool (ASK, text only, 16 KiB cap, binary omitted); prompts inserted by the user from the composer | S (tool), M (UI) | [C] no callers of `readResource`/`getPrompt` |
| 4 | Per-target policy | One key, `mcp.call` | Keys `mcp:<server>/<tool>`, default DENY, falling back to `mcp.call` during migration | M | [C] `ToolPolicy`, roadmap line 734 |
| 5 | Annotations | Not used | Keep ignoring them for policy; keep `readOnly = false` | S | [D] tools spec |
| 6 | Per-identity credentials (S4-F9) | Only master reaches MCP (`masterOnly`) | Keep master-only and record it as the decision. If clients ever get MCP, add per-identity vaults and per-identity policy first | Decision | [C] `NodeRuntime.kt:27`; audit S4-F9 |
| 7 | `mcp.tools` default | ASK | Keep ASK; alternative: publish names only (open question 10.6) | S | Audit S1-F5 |
| 8 | Plain HTTP on the LAN | Allowed without token; web UI says HTTPS only | HTTP only for loopback, or an explicit per-server "unencrypted local network" acknowledgement; block link-local `169.254.0.0/16` and unspecified addresses; do not follow redirects (as now) | S–M | [C] `McpEndpoint.validated`, `mcp-ui.js`; [D] SSRF guidance |
| 9 | Protocol version | Client sends 2025-06-18 | Keep; test against the later revision before changing the default | S | [D] security doc link |
| 10 | Client capabilities | Empty (no sampling, roots, elicitation) | Keep empty: servers cannot ask the model or the user through MCP; never offer roots (no filesystem exposure) | Decision | [C] `McpClient.initialize`; [D] spec |
| 11 | Health | Only the Refresh button | Per-server state: Ready, Needs review, Unreachable, Refused (401/403), N tools, last checked | S | [C] `mcp-ui.js` |
| 12 | OAuth for remote servers | Static bearer only | Phase P5: RFC 9728 and 8414 discovery, PKCE, RFC 8707 `resource`, loopback or HTTPS redirect, per-server consent, tokens in Keystore | L | [D] authorization spec |

### 6.3 Limits of MCP for plugins [O]

A server's initialization text, tool descriptions, resources and results cannot add
servers, change policy or raise a grant. A server cannot register other servers.

## 7. (c) UX

### 7.1 Administration → Extensions (master only)

- Top strip: "Extensions: on" with one "Turn off all extensions" action (confirmed).
- **Installed**: cards with name, version, publisher badge ("Built-in", "Signed by
  <publisher>", "Local file, unsigned"), state chip ("Active", "Off", "Needs review",
  "Update available", "Error") and contents ("2 skills · 1 preset · 1 MCP server, off").
  States are text, not colour alone.
- **Install from file**: document picker, then the review screen. Review shows
  publisher and key fingerprint, every request in plain language with risk, file list,
  MCP hosts, and an explicit note that tools start at Deny.
- **Capabilities**: three columns, as AGENTS requires: "Available now (verified on the
  phone)", "Available in host builds only", "To integrate". No claim beyond what was
  verified.
- **Audit**: last 50 events, with the export or clear action from section 5.11.

Placement: inside Administration, with MCP and Tools. Not a sixth top-level page.
The five-page structure from `docs/design.md` stays.

### 7.2 Chat

- The "+" menu keeps its toggles (Web, Deep research, Code, Images, MCP). The MCP row
  opens a sheet grouped by extension, not a flat server list.
- Skills: the existing skills dropdown (8 December instruction) shows a source badge,
  "from <extension>", and disabled skills appear greyed with the reason.
- Availability states for each row: Available; Ask before use; Off for this chat;
  Off by master; Server unreachable; Needs review. Text label on every state.
- Tool results from extensions render as a card: source, "untrusted content", arguments
  summary, expandable output. Built on the existing tool-card pattern
  (`docs/tool-cards.md`).
- Personal preference (per user, in Personalization): "Hide extension skills in my
  chats". It can only hide, never enable.

### 7.3 Visual and accessibility

Follow `docs/design.md` (palette, typography, dark and light tokens) and the 48 dp
target guidance in `docs/design-research-recommendations.md`. Labels are English, as the
interface language rule requires. The LAN web UI shows extension skills and tools only
to clients allowed to use them; it has no install or grant controls. [O]

## 8. (d) Phased roadmap

| Phase | Scope | Effort | Exit criteria |
| --- | --- | --- | --- |
| P0 | MCP hardening: items 1, 2, 3 (tool), 5, 8, 11 of 6.2 | S | Host checks for each item; LAN HTTP rule covered by a check |
| P0b | Per-target policy keys (item 4) with migration from `mcp.call` | M | Policy tests: unknown server DENY; migration keeps prior decisions |
| P1 | Package format, parser, hash check, staging, atomic commit, rollback, removal, registry | M | Host: traversal, symlink, bomb, hash mismatch, crash between commit steps; device: import, install, remove |
| P2 | Signature verification, trust store, grants, kill switch, audit | M | Host: signature fixtures, kill switch during pending approval; device: kill switch while an approval is open |
| P3 | Skills, presets and cards in chat; Extensions page; chat sheet grouping | M | UI states present; web UI checks; device screenshots in both themes |
| P4 | Sandboxed scripts as tools, reusing existing languages | M | Device: one script per language through the existing sandbox smoke pattern |
| P5 | OAuth for remote MCP | L, optional | Host test server with PKCE and audience checks; device browser return test |
| P6 | Registry browsing, metadata only | L, optional | Read-only list; no install from it |

Sizes are estimates [O], not measured.

### 8.1 Risks

- Users read "plugin" as "trusted code". Mitigation: the UI says what each item can do.
- Scope creep into native code. Mitigation: closed capability vocabulary; code review
  rule for any new content type.
- Skill text steers the model into unsafe calls. Mitigation: grants, policy and
  approvals stay outside model influence; review screen shows full text.
- Signature APIs differ across Android levels. Mitigation: check before P2.
- DNS rebinding to LAN endpoints. Mitigation: resolved-address check at connect time,
  no redirects (as now); to be verified.
- Prompt budget growth from plugin skills. Mitigation: fixed total budget.
- MCP spec changes. Mitigation: pin the revision in one place; test before bumping.

### 8.2 Verification

| Level | What can be verified | How |
| --- | --- | --- |
| Host | Parser, limits, hashes, signature, registry, atomic writes, policy keys, kill switch, MCP cache and endpoint rules | Kotlin `*Checks.kt` in `gateway/src/test` and `core/src/test`, following existing patterns |
| Host | UI states and web components | Existing web checks pattern |
| Phone | Install from file, review, rollback, removal, kill switch, MCP status, scripts in existing sandboxes | `androidTest` smoke, run by the agent that owns the device slot |
| Phone | Remote MCP over LAN HTTPS with a local test server | Loopback or LAN test server; token in Keystore |
| Cannot verify here | Third-party MCP servers over the internet, OAuth providers, behaviour across phone makers, long-run memory and battery under MCP load | Requires external accounts and devices not available to this project |

Evidence is recorded in `docs/verification.md` and `status record` when work starts,
with build and test output. No support claim without the phone run.


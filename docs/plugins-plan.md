# Plugins and extensions: definition, integration and roadmap

Status: proposal, 13 December 2026. No code changed. Nothing here is implemented or
verified on the phone. Evidence labels used below:

- **[D]** documented in a cited external source (URL in section 11);
- **[C]** observed in this repository (file and line-level references);
- **[O]** opinion or recommendation of this document.

Shared-document rule: no model vendor or assistant is named. Open-source tools and
the MCP specification are named by their product names.

Parts: this file (summary, current state, research, definition, non-goals, open questions);
[plugins-plan-design.md](plugins-plan-design.md) (section 5, package, install, policy, storage, audit);
[plugins-plan-mcp-ux-sequence.md](plugins-plan-mcp-ux-sequence.md) (sections 6 to 8: MCP, UX, roadmap and verification).

## 1. Recommendation

- A NodeLLM **plugin** is a versioned package, installed by the master, that
  contributes content the node already knows how to run and police: skills, prompt
  presets, MCP server templates, declarative UI cards and sandboxed scripts.
- A plugin is **not** native code, not an executable, not a process, and not
  HTML/JavaScript run in the LAN web UI. [O]
- Installation, grants, trust, secrets and the kill switch are **master-only**
  (native channel, as for `McpAdminRoutes`). A plugin can request capabilities; only
  the master grants them. `ToolPolicy` stays the single authority. [C][O]
- New tools from a plugin start at **DENY**, which is what `ToolPolicy.decide`
  already does for unknown tool names. [C]
- MCP stays the one external-tool protocol. It becomes one content type of the
  package, after hardening: servers start disabled (done), a negative cache for failed
  discovery (done), a read path for resources and prompts (done, through `mcp.call`), and
  per-target policy keys (open). [C]
- Android: no stdio MCP servers and no third-party binaries. Remote HTTP(S) MCP
  servers (LAN or internet) and first-party adapters compiled into the APK are the
  only paths that fit. [D][O]
- Phases: P0 MCP hardening (S), P1 package format and master install (M), P2 signing,
  grants, kill switch and audit (M), P3 content in chat (M), P4 scripts as tools (M),
  P5 OAuth for remote MCP (L, optional). Section 8.

Open decisions are in section 10. The most important is whether v1 requires publisher
signatures or only hash-pinned local files.

## 2. Current state in this repository [C]

| Area | Today | Where |
| --- | --- | --- |
| MCP client | Streamable HTTP only. Calls: initialize, tools/list, resources/list, prompts/list, tools/call. `readResource` and `getPrompt` exist but have no caller. Client declares empty capabilities (no sampling, roots or elicitation). | `gateway/.../McpClient.kt` |
| MCP registry | `servers.json`, at most 8 servers, token in `SecretVault`. `add()` creates servers with `enabled = false`; the master enables each one. | `McpServers.kt` |
| MCP cache | Tools cached 10 minutes, only after a successful listing. A failed discovery starts a negative cache: 60 s, then 120 s, then 300 s (cap); the master's Refresh clears it. A 401 or 403 is reported as "refused" with a text asking for the token, other failures as "unreachable". | `McpServers.kt`, `McpBackoff.kt` |
| MCP tools | `mcp.tools` (ASK default) and `mcp.call` (ASK by default in policy), both in `masterOnly`. `contentTrusted = false` metadata on results. | `McpTools.kt`, `NodeRuntime.kt:27` |
| Policy | `ToolPolicy`: rule per tool name, unknown tool = DENY; ASK approvals bound to identity, client, conversation, tool, argument digest and policy version. Policy key is `mcp.call`, not per server or per tool. | `core/ToolPolicy.kt` |
| Skills | `SkillLibrary`: master resources, 16 entries, 1536 enabled characters; `ModelSkills`: skills the model proposed and the master approved. No package or provenance concept. | `core/SkillLibrary.kt`, `gateway/ModelSkills.kt` |
| Sandbox | JavaScript (QuickJS), Python (MicroPython), Lua and SQL. Isolated service `android:isolatedProcess="true"`. 2 s, 16 MiB heap, 16 KiB output. | `docs/tools.md`, `AndroidManifest.xml:33-34` |
| MCP admin UI | Form labelled "HTTPS server URL", but the backend accepts `http://` without a token. | `web/mcp-ui.js`, `McpEndpoint.kt` |
| Node as MCP server | Stateless `/mcp` for external keys; exposes ALLOW tools only. | `McpServer.kt` |

Confirmed gaps:

1. Resources and prompts were listed but not readable. Closed in code: `mcp.call` reads them
   (`resource:read`, `prompt:get`, `McpReads.kt`), with host checks only; not verified on the
   phone. [C]
2. Policy cannot distinguish servers or tools: roadmap item "Permessi per
   server/tool/operazione/risorsa" is open. [C] `roadmap record`
3. Open audit items: S1-F5 (`mcp.tools` is ALLOW by default in the audit text, while
   the code says ASK; re-check before closing), S4-F9 (MCP credentials and Brave key
   not isolated per identity). [C] `docs/security-audit-2026-11-22.md`

## 3. External research

### 3.1 Other local-AI front-ends

- **Open WebUI** separates *Tools* (called by the model) from *Functions* (managed by
  the admin, change the application itself, never called by the model). *Pipelines*
  is a separate-worker framework that the docs now mark as legacy. Python code runs
  inside the server process; the docs warn to read the source before importing, and
  community listings are unaudited. [D, from search-result excerpts of
  docs.openwebui.com/features/extensibility/plugin/functions and the community page;
  the tools page was not fetchable (HTTP 404)]. Lesson [O]: in-process code is the
  default there. That is the path NodeLLM rejects on a phone.
- **LM Studio** has been an MCP host since 0.3.17. Servers are declared in an
  `mcp.json` file with editor-style notation (`url`, optional `headers`), or through
  an "Add to LM Studio" deeplink. Local and remote servers are both supported. The
  page warns that some servers run arbitrary code, read local files and use the
  network. No per-tool approval is described on that page. The API docs describe an
  "Allow calling servers from mcp.json" switch and an `allowed_tools` field. [D,
  lmstudio.ai/docs/app/plugins/mcp fetched; lmstudio.ai/docs/developer/core/mcp
  excerpt]. Lesson [O]: configuration file plus an allow switch. NodeLLM's
  differentiator is the per-tool policy and the master-only grant.

Both reference products treat extensions as trusted code or trusted configuration.

### 3.2 MCP specification, revision 2025-06-18

- Servers offer resources, prompts and tools. Clients offer sampling, roots and
  elicitation. Elicitation requests use primitive schemas (string, number, boolean).
  [D, specification overview excerpt]
- Tools are model-controlled, but "there **SHOULD** always be a human in the loop with
  the ability to deny tool invocations". Clients **MUST** treat tool annotations as
  untrusted unless they come from trusted servers. Tool results may carry
  `resource_link`, `structuredContent` and `isError`. Servers may send
  `notifications/tools/list_changed`. [D, fetched server/tools]
- Authorization is optional and applies to HTTP transports only. STDIO
  implementations "SHOULD NOT" use the OAuth flow and read credentials from the
  environment. Servers **MUST** publish RFC 9728 protected-resource metadata; clients
  **MUST** send the RFC 8707 `resource` parameter and use PKCE; servers **MUST**
  validate token audience; token passthrough is forbidden; tokens never go in the
  query string. [D, fetched basic/authorization]
- Security best practices: local servers need exact-command consent, sandboxing and
  least privilege; OAuth discovery URLs need HTTPS and private-range blocking; do not
  follow redirects blindly; session IDs are not authentication; proxy servers need
  per-client consent. [D, fetched basic/security_best_practices]
- The security document links a later revision (2025-11-25). It was not evaluated
  here. [D, link only]
- Registry: preview status. It stores metadata (`server.json`) that points to npm,
  PyPI, Docker or a public remote URL. Namespaces are verified through GitHub or DNS.
  It does not sign or hash-pin code, delegates scanning to package registries, and
  does not list private servers. Its docs say it is not meant to be consumed directly
  by host applications. [D, fetched registry/about]

### 3.3 Android constraints

- Targets API 29 and above cannot execute files from the app's writable home
  directory (W^X behaviour change). Google's NDK guidance says executable code should
  come from the APK. [D, developer.android.com behaviour-change notes for Android 10
  (search excerpt) and NDK changes doc]
- The community workaround is shipping executables as `lib*.so` in `jniLibs`, which
  extracts them with execute permission. Reported, not verified here. [O, to verify]
- `minSdk = 26`, `targetSdk = 35`. [C] `build.gradle`
- Consequence [O]: stdio MCP servers would require shipping the server binary in the
  APK (first-party only) or talking to another app's process through IPC. Neither is a
  plugin. Non-goal.
- Signature choice [O, to verify]: ECDSA P-256 with SHA-256 is available in the Java
  security providers at all supported API levels. Ed25519 in the platform provider
  may need API 33 or a bundled library; check before relying on it.

## 4. Definition

**Plugin** (docs term; the UI label is proposed as "Extensions", see section 10):
a package with a manifest and a closed list of files, each hash-pinned. The master
installs it. It contributes:

| Content | What it is | Runs where | Trust needed |
| --- | --- | --- | --- |
| Skills | Text guidance, read on demand like `skills.read` | Prompt context | Master install |
| Prompt presets | Templates in the prompt library (cloned to edit) | Composer | Master install |
| MCP server templates | Name, HTTPS endpoint pattern, default-disabled state, hints | Master creates the server | Per-host grant |
| UI cards | Declarative text, key/value rows, http(s) links, no script | Chat and Extensions page | Master install |
| Sandboxed scripts | Source for an existing sandbox language, exposed as a tool | Existing isolated service | Signed publisher, grant |

Not a plugin (non-goals, section 9): native libraries, executables, JavaScript, HTML
or CSS executed in the phone or LAN UI, anything that calls `ToolPolicy.configure`,
anything that changes node settings, approvals or secrets.

## 9. (e) Non-goals

- Native libraries, executables, shell, terminal, or stdio MCP servers from plugins.
- Root, accessibility services, or other apps' processes.
- Code or HTML run in the phone or LAN UI, from plugins or from MCP results.
- Plugin-provided permissions, approvals, secrets or settings.
- Installs from URLs, automatic updates, public marketplace in v1.
- Full Python or any new language runtime for plugins.
- Server-initiated sampling, roots or elicitation (until designed separately).
- Per-identity MCP credentials for clients (unless clients are given MCP access).
- Training, fine-tuning or dataset packaging.

## 10. Open questions for the user

1. **Term and label.** Use "Extensions" in the UI and "plugin" in documents? Confirm.
2. **Signatures in v1.** Do you want publisher signatures now (P2 moves earlier), or
   only hash-pinned local files at first?
3. **Plugin skills and client users.** Should plugin skills be visible to client users
   (open item S1-F6 applies to shared skills)? Recommendation: master-only by default.
4. **Skill budget.** Separate budget for plugin skills (1024 characters proposed) inside
   the unchanged total? Or share the existing 1536?
5. **LAN HTTP.** Allow plain HTTP for LAN MCP servers with an explicit per-server
   acknowledgement, or require HTTPS everywhere except loopback?
6. **`mcp.tools` default.** Keep ASK, or publish names only and keep argument schemas
   behind ASK?
7. **Per-target policy.** Accept the policy key change (item 4), with migration?
8. **OAuth.** Is remote OAuth needed for a real target server, or are static tokens
   sufficient for the first release?
9. **Scripts.** Which of the four existing languages should be allowed for plugin
   scripts first? Recommendation: JavaScript and SQL, because their tests are the
   most complete. [O]
10. **Language of this document.** Written in English as requested; the repository's
    other design documents are in Italian. Confirm which one should be kept.

## 11. Sources

- Open WebUI, extensibility and functions (search excerpts, not fetched in full):
  https://docs.openwebui.com/features/extensibility/plugin/functions ;
  community listings: https://docs.openwebui.com/ecosystem/community/plugins
- LM Studio, MCP in the app (fetched): https://lmstudio.ai/docs/app/plugins/mcp
- LM Studio, MCP in the API (search excerpt): https://lmstudio.ai/docs/developer/core/mcp
- MCP specification 2025-06-18, authorization (fetched):
  https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization
- MCP specification 2025-06-18, tools (fetched):
  https://modelcontextprotocol.io/specification/2025-06-18/server/tools
- MCP specification 2025-06-18, security best practices (fetched):
  https://modelcontextprotocol.io/specification/2025-06-18/basic/security_best_practices
- MCP specification 2025-06-18, overview (search excerpt):
  https://modelcontextprotocol.io/specification/2025-06-18
- MCP Registry, about (fetched; preview): https://modelcontextprotocol.io/registry/about
- Android behaviour changes for API 29 and above (search excerpt):
  https://developer.android.com/about/versions/10/behavior-changes-10
- Android NDK changes, bionic (search excerpt):
  https://android.googlesource.com/platform//bionic/+/refs/heads/android10-security-release/android-changes-for-ndk-developers.md

Repository references: `docs/tools.md`, `docs/permissions.md`, `docs/model-tools-plan.md`,
`docs/security-audit-2026-11-22.md`, `roadmap record`, `docs/unsloth-review.md`,
`docs/design.md`, `docs/design-research-recommendations.md`, `docs/tool-cards.md`,
`gateway/.../McpServers.kt`, `McpClient.kt`, `McpTools.kt`, `McpAdminRoutes.kt`,
`McpServer.kt`, `McpEndpoint.kt`, `core/.../ToolPolicy.kt`, `SkillLibrary.kt`,
`web/mcp-ui.js`, `android/app/src/main/AndroidManifest.xml`,
`android/app/src/main/java/nodellm/android/NodeRuntime.kt`.

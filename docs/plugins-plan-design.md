# Plugins plan, part 2: package, install, policy and storage

Part of [plugins-plan.md](plugins-plan.md). Evidence labels as in that file. Section numbers are kept.

## 5. (a) Plugin design

### 5.1 Package

- One `.nlplugin` ZIP file, chosen by the master with the system document picker.
- Limits [O]: 1 MiB compressed, 4 MiB expanded, 64 entries, manifest 64 KiB,
  script 32 KiB, compression ratio at most 20:1.
- Reader rejects absolute paths, `..`, symlinks, nested archives, duplicate names and
  any entry not listed in the manifest. This is a custom reader, not a generic
  extractor.

### 5.2 Manifest (illustrative)

```json
{
  "schema": 1,
  "id": "org.example.weather-notes",
  "name": "Weather notes",
  "version": "1.2.0",
  "publisher": { "name": "Example Labs", "keyId": "sha256:3f2a…" },
  "description": "Skill and an optional weather MCP server.",
  "requests": [
    { "capability": "skill.provide", "target": "weather-notes/summary", "risk": "low" },
    { "capability": "mcp.server", "target": "https://weather.example.net/mcp", "risk": "medium",
      "reason": "Current conditions. Token entered by the master." }
  ],
  "contents": {
    "skills": ["skills/summary.md"],
    "presets": [],
    "mcpServers": [{ "name": "Weather", "endpoint": "https://weather.example.net/mcp", "defaultEnabled": false }],
    "uiCards": [],
    "scripts": []
  },
  "files": { "skills/summary.md": { "sha256": "…", "bytes": 812 } },
  "signature": { "alg": "ECDSA-P256-SHA256", "value": "base64…" }
}
```

Field rules [O]: `id` is `[a-z0-9.-]{3,64}`; `version` is semver; `files` is a closed
list; `capability` values come from the closed vocabulary below. `mcpServers` entries
never contain tokens.

Capability vocabulary: `skill.provide`, `preset.provide`, `card.show`,
`mcp.server` (one host), `mcp.tool` (server/tool pair), `script.run` (one language).
Plugins never receive `policy.*`, `approval.*`, `secret.*` or `settings.*`.

### 5.3 Signing, pinning and provenance

- Signature over the canonical manifest bytes; the manifest pins each file by SHA-256.
  Verification fails closed.
- Trust store `trust.json`: publisher key fingerprints the master confirmed on the
  review screen. First use requires explicit confirmation; no automatic trust.
- Unsigned local files are allowed as "Local, unsigned" with hash pinning, and only
  for skills, presets and cards (section 5.10).
- At each load the installed tree is re-hashed against the registry. A mismatch
  disables that plugin with the error "modified after install".
- Provenance recorded per install: source file name, import time, publisher key id,
  manifest SHA-256, package SHA-256.
- Built-in content (T0) ships in the APK. Note: the release APK signing is an open
  audit item (S5-F4), so built-in trust rests on the build, not on a plugin key.

### 5.4 Install flow (master only, native channel)

1. Master picks a file. No install from a URL, no install from the LAN web UI, no
   automatic discovery in v1.
2. Staging in `extensions/staging/<uuid>/`: entry checks, size limits, hashes,
   signature.
3. Review screen (section 7.1): publisher, fingerprint, version, description, every
   request in plain language with its risk, file list, MCP hosts. All grant toggles
   start OFF. Default action "Install, keep off"; secondary "Install and turn on".
4. Commit: move to `packages/<id>/<packageSha>/` (atomic rename), then rewrite
   `registry.json` with `AtomicWrite` (existing helper in `core`). A crash between the
   two leaves an orphan directory, removed at the next start by reconciling
   `registry.json`.
5. Turning items on creates the MCP servers through `McpServers.add()` with
   `origin = <plugin id>`, `enabled = false` (see 6.2, item 1).

### 5.5 Update, rollback and removal

- Update: stage the new version, show the diff of requests, keep the previous version
  directory, switch the active pointer atomically. Grants that are unchanged carry
  over; new requests start OFF.
- Rollback: one step, available until the next update. It repoints the active version
  and turns off requests not granted by the old version.
- Removal: turn items off, delete the package directory, delete grants, remove MCP
  servers with that origin, delete their `SecretVault` slots (`ext-<pluginId>-*`),
  remove skills and presets, rewrite the registry. The UI reports the files and bytes
  it removed, from the node's own accounting. This is the physical deletion the
  master asked for.
- No automatic updates in v1 [O].

### 5.6 Storage layout

```
filesDir/extensions/
  registry.json          installed plugins, active version, origin, master switch
  trust.json             publisher key fingerprints confirmed by the master
  grants.json            per-capability grants (master only)
  packages/<id>/<sha>/   immutable package trees
  staging/<uuid>/        deleted at start-up
  audit/*.jsonl          bounded rotation: 4 files of 1 MiB
```

All registry writes go through `AtomicWrite` with a `.partial` file. A damaged
registry fails closed for extensions only: the node starts in extensions-off mode
and the master sees the error. This mirrors `SkillRegistryInvalid` for skills. [C]

### 5.7 Mapping to the policy and approval system

- Install, update and removal never call `ToolPolicy.configure` and never change a
  rule.
- Each tool a plugin provides gets a policy key `ext:<pluginId>/<tool>` with default
  DENY, following `ToolPolicy.decide` (`rules[tool] ?: DENY`). [C]
- The master sets Allow, Ask or Deny on the existing Configuration → Tools page.
- Grants only control whether an item is offered to the model. A grant can never raise
  a decision above the master's policy.
- Effective permission = grant AND policy AND ownership, which is what `decide` already
  checks (`resourceOwner`, `masterOnly`). Approvals stay bound to argument digest and
  policy version, as now. [C]
- Plugin-supplied text (skills, cards, tool descriptions, prompts, results) cannot
  change any of these. Nothing exposed to the model can install, grant or approve. [O]

### 5.8 Trust levels

| Level | Source | Allowed content | Network | Scripts | Default state |
| --- | --- | --- | --- | --- | --- |
| T0 Built-in | APK, first-party | skills, presets, cards, MCP templates | per-host grant | existing sandbox | On |
| T1 Signed | publisher key pinned by the master | all declared content | per-host grant | existing sandbox languages | Off until granted |
| T2 Local unsigned | file, hash-pinned | skills, presets, cards | none | none | Off until granted |
| T3 Remote URL or registry | not in v1 | none | none | none | Non-goal |

### 5.9 Resource limits and kill switch

- Packages: limits in 5.1. Plugin skills use their own budget (proposal: 1024
  characters), counted inside a fixed total for the prompt so the context budget does
  not grow. Open question 10.4.
- MCP: 8 servers in total (existing), 64 tools listed per server, existing 30 s read
  and 10 s connect timeouts, one call at a time per server, at most 20 MCP calls per
  model turn [O].
- Kill switch: Administration "Turn off all extensions", a master flag in
  `registry.json`. It is checked at every dispatch and before any plugin skill enters
  the prompt, like the revocation checks in `docs/tools.md`. Turning it off cancels
  pending approvals for extension tools. Per-plugin switches use the same path.
- Containment: scripts run in their existing isolated service; MCP runs over
  bounded HTTP with timeouts. A failing plugin disables only itself.

### 5.10 Untrusted output and prompt-injection defences

- Skills and presets are master-installed instructions. They are shown in full on the
  review screen and grant no permissions (existing wording in `SkillLibrary`). They can
  still steer the model, so the review text matters.
- Tool descriptions, resource contents, prompt contents, tool results and script output
  are untrusted data. Each is tagged with its source (`contentTrusted = false`, plus
  `source`), kept out of system instructions and never used to choose a decision.
  Descriptions are truncated (240 characters, as now).
- Annotations (`readOnlyHint`, `destructiveHint` and similar) are not used as policy
  input. The spec says they are untrusted [D].
- Approval UI shows the full arguments and the server host, so the master sees what
  leaves the node. [C]
- Name collisions: tools are addressed as `server` + `tool` (as now). Plugin tools are
  prefixed by plugin id; a duplicate tool id across packages is refused at install.
- Model output that asks to "install" or "enable" anything has no tool to call.

### 5.11 Logging and audit

Append-only JSONL, bounded (section 5.6). Each event records: type (install, update,
rollback, remove, grant, trust, kill switch, connect failure, tool decision), actor
(native master), plugin id and version, target, decision, timestamp, argument digest
(never raw arguments), result size, and for MCP the host only, never the full URL or
any token. Shown in Administration, last 50 events.


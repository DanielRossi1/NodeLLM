# MCP demo server: setup and expected results

This guide adds the bundled demo MCP server to NodeLLM on the phone. The server runs on a PC on the same
network. Everything it offers is synthetic.

## Status of the phone path

- The app's MCP client (`gateway/src/main/kotlin/nodellm/gateway/McpClient.kt`) speaks Streamable HTTP with
  protocol 2025-06-18. The host check `tools/mcp_demo_server_checks.py` covers the demo server side only.
- The phone has NOT been verified against the demo server.
- Plain http is expected to be blocked on the phone: `android/app/src/main/AndroidManifest.xml` sets
  `usesCleartextTraffic="false"`, which covers loopback too, whatever the server record says. Not verified on device.
- Self-signed certificates are not trusted: the client uses the default TLS trust store and has no pinning.
- So the phone needs an `https://` URL whose certificate Android already trusts (a publicly trusted CA for a name
  that resolves to the PC). Otherwise the phone shows the server as unreachable.

## 1. Start the demo server on the PC

```sh
python3 tools/mcp_demo_server.py --port 8765
```

It prints the URL to type on the phone, using the PC's current LAN address. Optional settings:

- `MCP_DEMO_TOKEN=<8-512 printable characters, no spaces>` requires a bearer token (401 without it).
  Generate one with `python3 -c "import secrets; print(secrets.token_urlsafe(24))"`.
- `--host <address>` binds one interface instead of all (default `0.0.0.0`).
- `--tls-cert <fullchain.pem> --tls-key <privkey.pem>` serves https with a certificate the phone trusts.
  Use a certificate from a CA that Android trusts. Do not use a self-signed certificate: the phone rejects it.

Stop the server with Ctrl+C. Requests are logged to stderr as method, path and status; the token is never logged.

## 2. Add the server on the phone

1. Open NodeLLM, then Administration, then the MCP section. The phone is the master: only it can do this.
2. Fill in:
   - Server name: letters, digits, spaces, `-` or `_` (for example `demo`).
   - Server URL: `https://<name-or-address>:8765/mcp`. Use the `https://` form printed by the server, with
     the trusted name. Keep "Allow unencrypted connection" off.
   - Access token (optional): the same value as `MCP_DEMO_TOKEN`. Leave it empty if the server has none.
3. Press "Add server". The server is added disabled.
4. Press "Refresh servers". A refused credential reads as refused; a missing or unreachable server reads as
   unreachable.
5. Press "Enable server", then tick the tools you want the model to use: `add`, `word_count`, `utc_time`.

## 3. Use it in chat

1. Open a chat, press "+", then "MCP".
2. Ask for a computation, for example "Use the demo server to add 2 and 3."
3. Approve the MCP call on the phone when the approval prompt appears. Tool calls are ASK by default, so the
   model cannot run a tool without your approval.

## 4. What to expect

| Tool | Input | Result |
|---|---|---|
| `add` | `a`, `b` (numbers) | the sum, for example `5` for 2 and 3 |
| `word_count` | `text` (string, up to 10,000 characters) | `3 words, 14 characters` for `one two  three` |
| `utc_time` | none | the current UTC time, ISO 8601, for example `2026-12-15T10:00:00+00:00` |

Bad arguments (for example `add` with text) come back as a tool error, not a crash. A request body over
64 KiB is refused with HTTP 413. Replies over 1 MiB are refused by the app.

## 5. Host check

```sh
python3 -I -B tools/mcp_demo_server_checks.py
```

It starts the server on 127.0.0.1 with an ephemeral port and checks initialize, tools, the 401 path, session
handling and TLS with a throwaway certificate (when the `openssl` CLI is present). Exit 0 means every check passed.

## Built-in tools and Android services

The app's own MCP server (**Built-in tools**, `BuiltinTools.kt`) needs no URL, token or network. Its tools are
`calc`, `utc_time`, `word_count` and `device_status`, which need no permission. Four more tools read Android
services. Each one is read-only and has its own switch in Administration > MCP > Built-in tools, OFF by default:

| Switch | Tool | Reads | Android permission |
|---|---|---|---|
| Calendar | `calendar_events` | up to 20 events in the next 1 to 14 days: title, start, end, location | `READ_CALENDAR`, asked when you switch it on |
| Contacts | `contacts_search` | up to 10 contacts matching a name, with up to 3 numbers and 3 emails each | `READ_CONTACTS`, asked when you switch it on |
| Location | `location_last_known` | the last stored fix, rounded to 2 decimals (about 1 km), with accuracy and age | `ACCESS_COARSE_LOCATION`, asked when you switch it on |
| Network status | `network_status` | Wi-Fi or mobile data, metered flag, internet access verified | `ACCESS_NETWORK_STATE`, a normal permission with no prompt |

- Turning a switch on asks Android for its permission. If you refuse, the switch stays off and the page says so.
  If you revoke the permission later in system settings, the switch stays on, the page shows "not granted", and
  the tool answers "Android permission not granted." without reading anything.
- A switch that is off hides its tool completely: it does not appear in `mcp.tools` results and adds nothing to the
  model's prompt. A call to it returns the off text, and nothing is read.
- The model still asks for each call (`mcp.call` is ASK) and the result is marked as untrusted data. Only the
  master can use these tools; client and web users cannot.
- Location never tracks the phone: it reads the stored fix and requests no new one, and it makes no network request
  or address lookup.
- Host checks: `BuiltinBridgeChecks`, `BuiltinServiceSwitchChecks` and `BuiltinServiceRouteChecks` in
  `tools/kotlin-checks.txt`. The Android sources are compiled by the Gradle build only; their reads on the phone
  are not verified yet.

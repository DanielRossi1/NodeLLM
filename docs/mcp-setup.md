# MCP demo server: setup and expected results

This guide adds the bundled demo MCP server to NodeLLM on the phone. The server runs on a PC on the same
network. Everything it offers is synthetic.

## Status of the phone path

- The app's MCP client (`gateway/src/main/kotlin/nodellm/gateway/McpClient.kt`) speaks Streamable HTTP with
  protocol 2025-06-18. The host check `tools/mcp_demo_server_checks.py` covers the demo server side only.
- The phone has NOT been verified against the demo server.
- Plain http is expected to be blocked on the phone: `android/app/src/main/AndroidManifest.xml` sets
  `usesCleartextTraffic="false"`, which covers loopback too, whatever the server record says. Not verified on device.
- Each server record has a certificate trust setting (section 2a): `system` (the default), `pinned` or `userCa`.
  With `system`, the phone needs an `https://` URL whose certificate Android already trusts. A self-signed
  certificate is refused in that mode and the server shows as unreachable, with the reason in `lastError`.
  Pinned and userCa settings are backend behaviour covered by host checks; their on-device behaviour is not verified yet.
  The host-side checks are `McpUserCaTrustChecks`, `McpPinnedTlsChecks`, `McpCertificateProbeChecks` and `McpLastErrorChecks`.

## 1. Start the demo server on the PC

```sh
python3 tools/mcp_demo_server.py --port 8765
```

It prints the URL to type on the phone, using the PC's current LAN address. Optional settings:

- `MCP_DEMO_TOKEN=<8-512 printable characters, no spaces>` requires a bearer token (401 without it).
  Generate one with `python3 -c "import secrets; print(secrets.token_urlsafe(24))"`.
- `--host <address>` binds one interface instead of all (default `0.0.0.0`).
- `--tls-cert <fullchain.pem> --tls-key <privkey.pem>` serves https. With the default `system` trust, use a
  certificate from a CA that Android trusts. For a self-signed or private-CA certificate, pin it or trust its CA
  (section 2a).

Stop the server with Ctrl+C. Requests are logged to stderr as method, path and status; the token is never logged.

## 2. Add the server on the phone

1. Open NodeLLM, then Administration, then the MCP section. The phone is the master: only it can do this.
2. Fill in:
   - Server name: letters, digits, spaces, `-` or `_` (for example `demo`).
   - Server URL: `https://<name-or-address>:8765/mcp`. Use the `https://` form printed by the server. Keep
     "Allow unencrypted connection" off. The certificate trust setting is `system` unless you change it in 2a.
   - Access token (optional): the same value as `MCP_DEMO_TOKEN`. Leave it empty if the server has none.
3. Press "Add server". The server is added disabled.
4. Press "Refresh servers". A refused credential reads as refused; a missing or unreachable server reads as
   unreachable.
5. Press "Enable server", then tick the tools you want the model to use: `add`, `word_count`, `utc_time`.

## 2a. Certificate trust (per server)

Each server has one trust setting. It is stored in the server record as `tlsTrust`. A record without it is `system`.

| Mode | Accepts | Hostname checked | Use it for |
|---|---|---|---|
| `system` | certificates chained to the platform trust store | yes | public CAs, the default |
| `userCa` | the platform trust store plus the CA certificates you installed on the phone | yes | a private CA installed in Android |
| `pinned` | only the one leaf certificate whose SHA-256 is pinned, while it is within its validity dates | no | a self-signed or private certificate on a LAN name or IP |

How to pin a certificate:

1. Start the server with its certificate. Note the `https://` URL.
2. On the phone, open Administration > MCP. Enter the URL, then ask for the certificate. The Administration page
   shows the certificate fingerprint to confirm before trusting. The same step is available through the master
   API: `POST /api/admin/mcp/servers/certificate` with `{"url":"https://host:8765/mcp"}` returns `sha256`, `subject`,
   `issuer`, `notBefore`, `notAfter` and `selfSigned`. It opens a TLS handshake only: it sends no request, saves
   nothing and enables nothing. Only an `https://` address is accepted, and it is rate limited.
3. Compare the fingerprint with the one printed or stored by the server owner. Only then save the server with
   `"tlsTrust":{"mode":"pinned","sha256":"<64 hex digits>"}`.

Rules that apply to every mode:

- Certificate settings need an `https://` URL. A plain http server cannot be pinned or set to userCa.
- A redirect is never followed, so it cannot move the connection to another host or change the trust setting.
- The host name lookup before each request is bounded by the request's connect timeout (3 s for session close, 10 s for
  calls). A host that does not resolve in time fails with `Could not resolve <host> within N s.` The connection itself
  still uses the host name for TLS and hostname checks, never a raw address.
- Sending the request has its own deadline, equal to the request's read timeout: socket read timeouts do not cover writes, so a
  server that stops reading would otherwise block the call. The connection is closed and the last error reads `The server
  stopped accepting the request.` The TLS handshake's own writes are not covered by this deadline (they are small and
  read-bound). Verified on the host only (`McpSendDeadlineChecks`), not on the phone.
- Name lookup happens only on a direct connection. Behind a system proxy the proxy resolves the target, so a name only the proxy
  knows works. A direct lookup returns up to four addresses (both IP families); they are tried in order within the one connect
  timeout (each attempt gets half of what is left). A TLS failure ends the search; other failures move to the next address.
- One call has one overall deadline (the read timeout plus 10 s) that covers the handshake, an expired-session retry and the reply;
  each stage's timeouts are cut to what is left. Cancelling the run closes the connection in use, and the call ends as
  `The MCP call was cancelled.`
- A send timer that fires just after the send completed is ignored, so a request that was sent is never reported as a send
  timeout (and never retried). A session id is adopted only from a 2xx answer. A small request leaves in one write, with TCP_NODELAY.
- The TLS context of a pinned or userCa server is built once and reused; a new pin is a new context, and the user's installed CAs
  are read again after 60 s.
- The certificate probe uses the app's TLS protocols and ciphers and the punycode name for SNI and lookup. Behind a system proxy it
  refuses with `Certificate check can't go through a proxy.`, because its handshake would not use the proxy.
- Admin failures (tool refresh, certificate probe) are 502 `MCP_UNREACHABLE` with the fixed text of `lastError`, never the raw
  exception message; a parser or transport rejection from the server is a 502, not a 400. Any other unexpected failure is a 500
  `MCP_FAILED` with a fixed message. A reply over the size limit reads `The MCP server's reply was larger than this node accepts.`;
  an error object sent by the server reads `The MCP server reported an error for this request.` (its text is not copied).
- An external server cannot be named `builtin` or `Built-in tools` (any case); the built-in server would shadow it.
- The phone never trusts a certificate because the server asks it to. Only the master changes the setting, and
  each change is written to the app log without the fingerprint.
- Reading the server list shows the mode, and the fingerprint only for `pinned`.
- A pinned certificate that expires stops being accepted. Pin the new certificate when it is renewed.
- `userCa` keeps the hostname check for every trust store it combines. A certificate that names another host is refused,
  even when the CA itself is trusted. A chain from a CA the user did not install is refused.
- Each server record shows `lastError` in the server listing: the reason its last connection attempt failed, or `null`
  when the last attempt succeeded or none was made. The text is fixed, never contains a token, URL or server reply, and is
  at most 300 characters. Examples: an untrusted issuer under `system` names the `userCa` option or pinning; a changed
  pinned certificate asks for a new pin; an expired certificate says so. Changing the trust setting clears it.
- The certificate probe bounds its name lookup and its handshake by the same five-second timeout. A host that does not
  resolve in time is reported as a timeout, not waited for.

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
`calc`, `utc_time`, `word_count` and `device_status`, which need no permission. Seven more tools read Android
services, and five change state or put text in front of the person: a calendar event, an alarm, a timer, a dismissal and a message draft. Each service has its own switch in
Administration > MCP > Built-in tools, OFF by default. The reading tools are read-only. The changing tools are never
read-only: the master approves every call.

| Switch | Tool | Reads | Android permission |
|---|---|---|---|
| Calendar | `calendar_events` | up to 20 events in the next 1 to 14 days: title, start, end, location | `READ_CALENDAR`, asked when you switch it on |
| Contacts | `contacts_search` | up to 10 contacts matching a name, with up to 3 numbers and 3 emails each | `READ_CONTACTS`, asked when you switch it on |
| Location | `location_last_known` | the last stored fix, rounded to 2 decimals (about 1 km), with accuracy and age | `ACCESS_COARSE_LOCATION`, asked when you switch it on |
| Network status | `network_status` | Wi-Fi or mobile data, metered flag, internet access verified | `ACCESS_NETWORK_STATE`, a normal permission with no prompt |
| Microphone | `microphone_transcribe` | speech heard during the call (1 to 30 seconds, optional BCP-47 language), transcribed on the phone by the app's speech engine through the node queue | `RECORD_AUDIO`, asked when you switch it on; needs an active speech model; *host verified, not yet verified on the phone* |
| Microphone | `microphone_level` | loudness over 1 to 10 seconds: average and peak in dBFS of the raw microphone signal, with no echo or noise processing (relative to full scale, not calibrated dB SPL); *not yet verified on the phone* | `RECORD_AUDIO`, asked when you switch it on |
| Sensors | `sensors_read` | one fresh reading (bounded wait, at most 2 s) of the sensors the phone has. Default: one short line per available sensor with its value (at most two decimals, vectors as x/y/z) and plain meaning; the meaning replaces the purpose, which appears only when a reading has no meaning. Missing sensors collapse into one line ("Not on this phone: pressure (altitude/weather), temperature, humidity."), and present sensors without a reading into one more. Optional `details` (boolean, default false) adds each sensor's purpose, names every missing sensor one by one, and appends the declared-sensor inventory (deduplicated, at most 40 listed; step counter and detector are listed as needing an extra permission, not enabled). The default answer is at most 1800 characters, the details answer at most 4000; longer output is cut at whole lines and says so. *not yet verified on the phone* | none |
| Camera | `camera_capture` | one JPEG photo from the back (default) or front camera, longest edge at most 1920 px, attached to the result; *not yet verified on the phone* | `CAMERA`, asked when you switch it on |
| Calendar events (writing) | `calendar_add_event` | adds one event to the primary writable calendar: title, start and end (or `duration_minutes`), optional all-day, location, notes; at most 30 days; *calendar_add_event verified on the phone 2026-12-18 up to the provider: the call parses, is approved and runs, and the app answers "No calendar on this phone accepts new events. Add a calendar account first." because this phone has no calendar account; the insert itself is not yet verified* | `READ_CALENDAR` and `WRITE_CALENDAR`, asked when you switch it on; the switch is separate from Calendar reading |
| Alarms | `alarm_set` | asks the Clock app to set an alarm at a 24-hour time, optionally on days; *verified on the phone 2026-12-18: "Metti una sveglia alle 7:30" reached the Clock app (next alarm clock 2026-12-19 07:30 in dumpsys alarm)* | `com.android.alarm.permission.SET_ALARM` (normal, granted at install) |
| Alarms | `timer_set` | asks the Clock app for a countdown of 1 to 86400 seconds, optional label; *verified on the phone 2026-12-18: a 120 s timer was started (hourglass 01:29 in the status bar, deskclock TIMER_EXPIRED alarm registered)* | as above |
| Alarms | `alarm_dismiss` | asks the Clock app to dismiss the next alarm, one at a time, or one with a label; *not yet verified on the phone* | as above |
| Text message drafts | `sms_draft` | opens the phone's messaging app with a recipient (a phone number: digits, a leading `+`, spaces and dashes, 3 to 20 digits; or a contact name when the Contacts switch is on) and a message of at most 1000 characters already typed in. The person presses Send there; NodeLLM never sends, holds no SMS permission and cannot tell whether it was sent. Several matching contacts, a contact without a number, or a name with Contacts off are refused with a reason; *not yet verified on the phone* | none (the app declares no SMS permission) |

- Turning a switch on asks Android for its permission. If you refuse, the switch stays off and the page says so.
  If you revoke the permission later in system settings, the switch stays on, the page shows "not granted", and
  the tool answers "Android permission not granted." without reading anything.
- A switch that is off hides its tool completely: it does not appear in `mcp.tools` results and adds nothing to the
  model's prompt. A call to it returns the off text, and nothing is read.
- Message drafts (`sms_draft`) are reached only through `mcp.call` and need NodeLLM visible, like the alarm intents; with no messaging app the tool says so. Results show a name or the number redacted to its last two digits, never the text, and the app logs neither. The tool always asks the master; no run-without-asking mark covers it.
- Calendar writing and alarms are reached only through `mcp.call`, which is ASK, so each call waits for the master.
  Every result says what was sent, not what was done. The Clock app may ask the person to confirm an alarm, and
  NodeLLM cannot read back whether it was saved. Other apps cannot delete alarms silently, so a dismissal is not confirmed.
  These calls need NodeLLM visible on the phone; with no clock app that handles the request the tool says so.
  An event is written only after approval and only to a visible calendar with write access; no calendar id is fixed.
- The model still asks for each call (`mcp.call` is ASK) and the result is marked as untrusted data. Only the
  master can use these tools; client and web users cannot.
- The microphone works only while NodeLLM is visible on the phone (started and not stopped, so a system dialog over the app does not stop it), because Android bars background microphone use for this app; otherwise the tool answers "Open NodeLLM on the phone to use the microphone." One microphone request runs at a time. If Android delivers only digital silence (the phone's microphone privacy toggle is on), `microphone_level` answers "The microphone returned only digital silence. It may be turned off in the phone's privacy settings (Quick settings > Microphone access)." instead of reporting -120 dBFS. Transcription records once with the same capture as hands-free and then runs as one job on the node's own speech queue, with the master's active speech model (Models > Speech). Nothing goes to Android's speech recognizer or to a cloud service. Without an active speech model the tool answers "No speech model is active. Install one in Models." and records nothing. The language is the argument when given, otherwise the profile's speech language; an English-only model always decodes English. The recording stops at the requested length, without early stop on silence. An empty transcript answers "No speech was heard."
- The microphone records only while its tool call runs, for at most 30 seconds (transcription) or 10 seconds (level).
  Speech-to-text runs on the phone only. Sound levels are dBFS relative to full scale, not calibrated dB SPL. `microphone_level` reads the raw signal (no echo cancellation, noise suppression or gain control, where the device offers an unprocessed source); `microphone_transcribe` keeps the conversation input, which suits speech recognition.
- The camera takes one photo per call, only while NodeLLM is visible on the phone, and only after you approve that call. The photo has no location tag, is not recorded or streamed, and is kept only in your own attachments. The attachment camera button still opens the system camera app; because the app now declares `CAMERA`, that button asks for the permission first.
- Sensors that the phone lacks are reported as not available; no value is invented for them. A sensor the phone has but that delivered no event within the wait is reported as present without a reading, not as missing.
- Sensor meanings use conservative bands, documented in `SensorsBridge.kt`: light under 1, 50, 500 and 10,000 lx (dark, dim indoor, normal indoor, bright or overcast, daylight); accelerometer steady when within 1.5 m/s² of 9.81 (flat, upright, landscape or tilted by the gravity direction, tilted meaning no axis carries 80% of the total), otherwise being moved or shaken; gyroscope still under 0.05 rad/s and quick from 1 rad/s; magnetic field outside 25 to 65 µT is flagged as possible interference; linear acceleration still under 0.5 and being moved from 3 m/s². Altitude from pressure uses the standard-atmosphere formula with a 1013.25 hPa sea-level reference and is approximate: weather can shift it by tens of metres. Proximity is near only below the sensor's own maximum range, since many sensors are binary. Temperature and humidity are measured near the phone and the phone's heat can raise the temperature.
- Sensor reads need no permission and never wait for significant motion, which is a trigger sensor and only reports that it exists.
- Location never tracks the phone: it reads the stored fix and requests no new one, and it makes no network request
  or address lookup.
- Host checks: `BuiltinBridgeChecks`, `BuiltinServiceSwitchChecks`, `BuiltinSmsChecks` and `BuiltinServiceRouteChecks` in
  `tools/kotlin-checks.txt`. The Android sources are compiled by the Gradle build only; their reads on the phone
  are not verified yet.

## Run without asking (master setting)

`mcp.call` is ASK by default, so each call waits for the master. The master can mark calls to run without that prompt:

- **Per server** ("Run without asking" under a server's name): every tool of that server runs unasked.
- **Per tool** (the second switch on each tool row): only that tool runs unasked. The built-in server has the same two levels.
- **From the approval card**: "Always allow" on an `mcp.call` card approves that one call, then marks its tool for the server.
  An "Always allow" in the admin approval list works the same way.
- Turning a mark on asks first, with the exact scope. The built-in server's switch adds: "Does not cover tools that act on your phone
  or read private data: they always ask."

### Always-ask built-in tools

Built-in tools that act on the phone or read private data ALWAYS create an approval prompt for the master. The node enforces this
(`McpAutoApproval.SENSITIVE_SERVICES`, `ToolConsent`); the web only hides the controls. No per-server "Run without asking", per-tool
mark, "Always allow" or composer "Auto-approve allowed actions" covers them, for any identity or entry point (chat, LAN clients,
API keys, Work, deep research, skills: every call goes through the same tool broker). An ALLOW policy does not skip the prompt either,
and a queued run executes only on the approval of that very call. Tool rows show "Always asks: acts on your phone or reads private
data." instead of a switch; approval cards omit "Always allow".

| Tool(s) | Why it always asks |
| --- | --- |
| `camera_capture` | takes a photo |
| `microphone_transcribe`, `microphone_level` | records sound |
| `sms_draft` | opens a message addressed to a person |
| `calendar_add_event` | writes to the calendar |
| `alarm_set`, `timer_set`, `alarm_dismiss` | changes alarms and timers |
| `calendar_events` | reads private schedule data |
| `contacts_search` | reads names, numbers and emails |
| `location_last_known` | reads the position |

Outside the set: `sensors_read` and `network_status` (no personal content, no effect on the phone), `device_status`, `calc`, `utc_time`
and `word_count` (computation or non-personal device state). External servers are never in the set.

Marks saved before this rule (a per-tool mark, or the built-in server switch) are ignored for these tools at read time: nothing is
rewritten, nothing crashes, and the admin listing no longer shows them. The admin route refuses to set a mark for them (HTTP 400);
clearing is always accepted.

Precedence, from strongest to weakest:

1. **DENY** on `mcp.call` in the master's tool policy blocks everything, marked or not. An **ALLOW** policy does not skip the prompt of an always-ask built-in (see above).
2. A disabled server or a disabled tool never runs, marked or not. Disabling a server or tool keeps its mark, so enabling it again restores the run-without-asking behaviour.
3. The master's mark (never for an always-ask built-in) works in every composer mode, including the default **Ask** and **Auto-approve reads**. An unmarked call still follows the composer mode.
4. The phone master's marks (checked after DENY, disabled and master-only rules) approve a call at admission. Only the master identity is covered: other identities always prompt.
5. **Auto-approve allowed actions** pre-approves the master's other `mcp.call` calls that policy asks about, but never an always-ask built-in. Other built-ins, such as `sensors_read`, and external servers follow the mode.
6. The mark is checked again just before the call runs, so clearing it stops a run that is still queued.

What the marks do not change: the server still answers only the tools it listed; tool descriptions and annotations sent by a
server are never read for this decision; every result stays untrusted data. A mark is stored in `servers.json` (per server:
`autoApprove`, `autoApproveTools`) or `builtin.json` (`autoApprove`, `autoApproveTools`); a record without the fields reads as off.
Tool names are limited to letters, digits, `_`, `.` and `-`, up to 64 characters, and the reserved reads `resource:read` and
`prompt:get` cannot be marked by name.

A damaged `builtin.json` reads as the last good copy (`builtin.good`, written with every save). With no good copy the built-in server reads
as off with no service switched on, and the admin page shows the notice, until the master saves; it never reads as the defaults.

Admin routes (master only, native channel): `PUT /api/admin/mcp/{id}` accepts `autoApprove` and `autoApproveTools`;
`PUT /api/admin/mcp/{id}/tools/{tool}` accepts `{"autoApprove": true|false}`. The listing shows `autoApprove`,
`autoApproveTools` (without always-ask tools) and, for the built-in server, `sensitiveTools`.

Host checks: `McpAutoApprovalChecks` (`tools/kotlin-checks.txt`) and `tools/mcp_auto_approve_checks.mjs` (`tools/check-web.sh`).
Not verified on the phone: the card buttons, the note on tool rows and that each always-ask tool prompts (to be checked silently).

### Fix verified on the phone, 2026-12-18 (timers, alarms, calendar "Conversation failed")

- Cause of "Conversation failed": more than 8 built-in tool hints made the run fail; the cap is now 32 (`HarnessBlocks`), with dedup in `McpServers.builtinHints`.
- Cause of refused calls once that was fixed: the Hermes JSON parser refused the nested `arguments` object of `mcp.call`, so no built-in call could run from a Hermes-style model; it is now accepted for `mcp.call` only (as JSON text). A model that drops the last `}` before an explicit `</tool_call>` is repaired (one or two brackets, never inside a string).
- `alarm_set` accepts `days` as an array of names and treats `0`, `none`, `once`, `never`, `no` and an empty array as a one-time alarm; `calendar_add_event` accepts `end` together with an agreeing `duration_minutes`. Optional arguments are marked `?` in the prompt and stay out of its example.
- Phone result with Qwen3VL-2B (build/screens-20261218-s/): timer 120 s: Completed, Clock timer running; alarm 07:30: "Sent to the Clock app" and next alarm 2026-12-19 07:30; calendar: refused with "No calendar on this phone accepts new events" (no calendar account on the phone, `content query` on calendars returns nothing). The small model sometimes picks the wrong tool or refuses in prose; those runs are model quality, not app failures.

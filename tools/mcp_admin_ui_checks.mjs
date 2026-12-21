// MCP administration copy and state rules (P0): new servers read as disabled, the review step is named, plain http is
// described as allowed only with the acknowledgement, and no copy claims HTTPS-only while plain http can be enabled.
import assert from 'node:assert/strict';
import { markup, stateText, enableSummary, builtinNote, isBuiltinServer, removable, permissionText, serviceStateText, serviceSwitch, enabledSwitch, nodeSwitch, isHttps, trustText, trustBody, formatFingerprint, certificateLines, lastErrorText, showsServerAutoApprove, DISABLED_AUTO_NOTE } from '../web/mcp-ui.js';
import { installFakeDocument } from './fake_dom_lib.mjs';

installFakeDocument();

const enabled = { name: 'docs', enabled: true, state: 'enabled', allowUnencrypted: false };
assert.equal(stateText({ enabled: false, state: 'disabled' }), 'Disabled — review tools, then enable', 'a new server reads as disabled, with the review step');
assert.equal(stateText(enabled), '', 'a healthy enabled server adds no text: its switch already says enabled');
assert.equal(stateText({ enabled: true, state: 'unreachable', retryInSeconds: 120 }), 'Unreachable — retry in 120 s, or Refresh servers now');
assert.match(stateText({ enabled: true, state: 'refused' }), /Refused by the server/);

const summary = enableSummary('docs', [{ name: 'search' }, { name: 'fetch' }]);
assert.equal(summary.title, 'Enable “docs”?');
assert.match(summary.text, /search, fetch/, 'the enable confirmation lists the discovered tools first');
assert.match(enableSummary('empty', []).text, /returned no tools/);

const html = markup();
const refreshLabel = html.match(/data-mcp-refresh>([^<]+)<\/button>/)?.[1];
assert.equal(refreshLabel, 'Refresh servers', 'the refresh button has one label');
assert.ok(stateText({ enabled: true, state: 'refused' }).endsWith(`then ${refreshLabel}`), 'the refused hint names the refresh button');
assert.ok(stateText({ enabled: true, state: 'unreachable', retryInSeconds: 5 }).endsWith(`or ${refreshLabel} now`), 'the unreachable hint names the refresh button');
assert.match(html, /New servers start disabled: review their tools, then enable them/);
assert.match(html, /id="mcp-plain" type="checkbox"/, 'the plain-http acknowledgement is a checkbox, unticked by default');
assert.doesNotMatch(html, /HTTPS server URL/, 'the old HTTPS-only label is gone');
assert.match(html, /Allow unencrypted connection/);
assert.doesNotMatch(html, /<input id="mcp-plain" type="checkbox" checked/, 'the acknowledgement is off by default');
// The built-in server: fixed id, no URL, token or removal; its note says so, and external servers keep every action.
assert.ok(isBuiltinServer({ id: 'builtin' }), 'the fixed id is the built-in server');
assert.ok(!isBuiltinServer({ id: '6f1c2b4a-9d3e-4e7a-8b21-0c5d7e9f1a2b' }), 'a server id from the master is not the built-in server');
assert.equal(removable({ id: 'builtin' }), false, 'the built-in server has no remove action');
assert.equal(removable({ id: '6f1c2b4a-9d3e-4e7a-8b21-0c5d7e9f1a2b' }), true, 'an external server can be removed');
assert.match(builtinNote, /no URL or token, and it cannot be removed/, 'the built-in note says what cannot be changed');
// Android service bridges: each switch shows its permission state, and an ON switch without the permission says so.
assert.equal(permissionText({ permissionGranted: true }), 'Android permission: granted');
assert.equal(permissionText({ permissionGranted: false }), 'Android permission: not granted', 'a missing permission reads as not granted');
assert.equal(serviceStateText({ enabled: false, permissionGranted: false, requestDenied: false }), 'Off: the model cannot see this tool.', 'an OFF service is described as hidden');
assert.match(serviceStateText({ enabled: false, permissionGranted: false, requestDenied: true }), /did not grant the permission/, 'a refused request is explained');
assert.match(serviceStateText({ enabled: true, permissionGranted: false }), /Android permission not granted/, 'ON without the permission names the tool answer');
assert.match(serviceStateText({ enabled: true, permissionGranted: true }), /^On: /, 'an ON granted service reads as on');
// Switches: each is a role=switch named by its label, shows the state the node reports, and a change the node has not
// confirmed (refused, or answered later by Android) shows that state again, also when the save fails.
const service = { id: 'calendar', label: 'Calendar', description: 'Reads calendar events.', enabled: false, permissionGranted: false, requestDenied: false };
const calendar = serviceSwitch(service, async () => {});
const calendarInput = calendar.querySelector('input');
assert.equal(calendar.children[0].textContent, 'Calendar', 'the service switch is labelled by the service name');
assert.equal(calendarInput.getAttribute('role'), 'switch');
assert.equal(calendarInput.getAttribute('aria-label'), 'Calendar');
assert.equal(calendarInput.checked, false, 'a switch reflects the node state: off');
await calendarInput.click();
assert.equal(calendarInput.checked, false, 'a tap that the node does not confirm reverts to the node state (denied or unanswered)');

const sent = [];
const denied = serviceSwitch({ ...service, enabled: false }, async checked => { sent.push(checked); });
await denied.querySelector('input').click();
assert.deepEqual(sent, [true], 'the tap is sent as the requested state');
assert.equal(denied.querySelector('input').checked, false, 'a permission request that is not granted leaves the switch off');

// The text message draft switch: a permission-free service, so a tap that the node confirms stays on, and it starts off.
const smsService = { id: 'sms', label: 'Text message drafts', description: 'Opens the Messages app with a message ready to send.', enabled: false, permissionGranted: true, requestDenied: false };
const smsSent = [];
const sms = serviceSwitch(smsService, async checked => { smsSent.push(checked); smsService.enabled = checked; });
assert.equal(sms.children[0].textContent, 'Text message drafts');
assert.equal(sms.querySelector('input').getAttribute('role'), 'switch');
assert.equal(sms.querySelector('input').checked, false, 'the draft switch is off by default');
await sms.querySelector('input').click();
assert.deepEqual(smsSent, [true]);
assert.equal(serviceSwitch({ ...smsService, enabled: true }, async () => {}).querySelector('input').checked, true, 'a draft switch the node reports on is shown on');
assert.match(serviceStateText({ enabled: true, permissionGranted: true }), /^On: /);

const failing = serviceSwitch({ ...service, enabled: false }, async () => { throw new Error('Android refused'); });
await assert.rejects(failing.querySelector('input').click(), /Android refused/);
assert.equal(failing.querySelector('input').checked, false, 'a failed save still reverts the switch to the node state');

// A run-without-asking switch that the node saved stays on: the state is read again after the change settles.
const mark = { on: false };
const saved = nodeSwitch({ label: 'Run without asking', state: () => mark.on, ariaLabel: 'tool runs without asking', change: async checked => { mark.on = checked; } });
await saved.querySelector('input').click();
assert.equal(saved.querySelector('input').checked, true, 'a saved mark stays shown');
const refused = nodeSwitch({ label: 'x', state: () => mark.on, ariaLabel: 'x', change: async () => { throw new Error('no'); } });
await assert.rejects(refused.querySelector('input').click(), /no/);
assert.equal(refused.querySelector('input').checked, true, 'a failed change shows the node state');

const enabledRow = enabledSwitch({ name: 'docs' }, async checked => { sent.push(checked); });
const enabledInput = enabledRow.querySelector('input');
assert.equal(enabledInput.getAttribute('aria-label'), 'docs enabled', 'the enable switch names its server, not just Enabled');
assert.equal(enabledRow.children[0].textContent, 'docs enabled', 'the label comes first and names the server once');
assert.equal(enabledRow.children.at(-1), enabledInput, 'the switch is the last child of the row');
const builtinRow = enabledSwitch({ name: 'Built-in tools' }, async () => {});
assert.equal(builtinRow.children[0].textContent, 'Built-in tools enabled', 'the built-in row reads Built-in tools enabled');
assert.equal(builtinRow.children.at(-1), builtinRow.querySelector('input'), 'the built-in switch sits last in its row');
assert.equal(enabledInput.checked, true, 'an enabled server shows the switch on');
await enabledInput.click();
assert.equal(enabledInput.checked, true, 'turning it off reverts until the node confirms the change');
assert.deepEqual(sent.at(-1), false, 'turning the switch off asks the node to disable the server');
// Certificate trust: only https addresses carry a trust setting, the server row names the mode, and the payload matches the wire format.
assert.equal(isHttps('https://example.org/mcp'), true);
assert.equal(isHttps('  HTTPS://lan.example/mcp'), true, 'the scheme is matched without case and after trimming');
assert.equal(isHttps('http://192.168.1.20:8765/mcp'), false, 'plain http never carries a trust setting');
assert.equal(isHttps(''), false);
assert.equal(trustText({ url: 'https://example.org/mcp', tlsTrust: { mode: 'system' } }), 'Certificate trust: System');
assert.equal(trustText({ url: 'https://example.org/mcp' }), 'Certificate trust: System', 'a record without the field is the system setting');
assert.equal(trustText({ url: 'https://lan.example/mcp', tlsTrust: { mode: 'userCa' } }), 'Certificate trust: Phone-installed CAs');
assert.equal(trustText({ url: 'https://lan.example/mcp', tlsTrust: { mode: 'pinned', sha256: 'ab'.repeat(32) } }), 'Certificate trust: Pinned certificate');
assert.equal(trustText({ url: 'http://192.168.1.20/mcp', tlsTrust: { mode: 'system' } }), 'Certificate trust: not used on plain http');
assert.deepEqual(trustBody('system'), { mode: 'system' }, 'system sends no fingerprint');
assert.deepEqual(trustBody('userCa'), { mode: 'userCa' }, 'the wire name for installed CAs is userCa');
assert.deepEqual(trustBody('pinned', 'cd'.repeat(32)), { mode: 'pinned', sha256: 'cd'.repeat(32) });
const fingerprint = formatFingerprint('0a1b'.padEnd(64, 'f'));
assert.equal(fingerprint.split(' ').length, 32, 'a SHA-256 is shown as 32 byte pairs');
assert.match(fingerprint, /^0A 1B FF /, 'the pairs are upper case and separated by spaces');
assert.equal(formatFingerprint(null), '', 'a missing fingerprint shows nothing');
const selfSigned = { subject: 'CN=lan', issuer: 'CN=lan', notBefore: '2026-01-01T00:00:00Z', notAfter: '2027-01-01T00:00:00Z', selfSigned: true, sha256: 'ab'.repeat(32) };
const lines = certificateLines(selfSigned);
assert.equal(lines[0], 'Subject: CN=lan');
assert.equal(lines[1], 'Issuer: CN=lan');
assert.equal(lines[2], 'Valid from 2026-01-01T00:00:00Z to 2027-01-01T00:00:00Z');
assert.match(lines[3], /^Self-signed: no certificate authority vouches/, 'a self-signed certificate is named as such');
assert.equal(certificateLines({ ...selfSigned, selfSigned: false })[3], 'Issued by a certificate authority. Pinning still accepts only this one certificate.');
assert.match(lines[4], /^SHA-256: AB AB /, 'the fingerprint line is grouped in pairs');
assert.equal(lastErrorText({ lastError: null }), '', 'no last error adds no text');
assert.equal(lastErrorText({}), '');
assert.equal(lastErrorText({ lastError: 'Certificate is self-signed.' }), 'Last error: Certificate is self-signed.');
assert.match(html, /data-mcp-trust-slot/, 'the add form has a slot for the certificate trust control');
assert.match(html, /<input id="mcp-plain" type="checkbox">/, 'the plain-http checkbox stays before the trust control');
console.log('MCP admin UI checks passed: disabled state and review copy, enable confirmation, plain-http acknowledgement wording, built-in server identity and no removal, service permission copy, switch roles and labels, node-state reverts, certificate trust labels and payloads, certificate lines, last error text');

// "Run without asking" for the whole server appears only for an enabled server.
assert.equal(showsServerAutoApprove({ enabled: true }), true, 'an enabled server shows the server-wide switch');
assert.equal(showsServerAutoApprove({ enabled: false, autoApprove: true }), false, 'a disabled server hides it');
assert.equal(showsServerAutoApprove(null), false);
assert.match(DISABLED_AUTO_NOTE, /Enable the server/);

// The built-in server's switch states its scope, and phone-acting tools show a note instead of a switch.
import { SERVER_SCOPE_NOTE, ALWAYS_ASKS_NOTE, isSensitive } from '../web/mcp-auto-approve.js';
assert.match(SERVER_SCOPE_NOTE, /always ask/, 'the per-server switch note says phone-acting tools always ask');
assert.match(ALWAYS_ASKS_NOTE, /Always asks/);
assert.equal(isSensitive({ id: 'builtin', sensitiveTools: [] }, 'alarm_set'), true, 'alarm_set shows the note even before the node lists it');
assert.equal(isSensitive({ id: 'builtin', sensitiveTools: [] }, 'calc'), false, 'a harmless tool keeps its switch');

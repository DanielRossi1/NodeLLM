// MCP administration copy and state rules (P0): new servers read as disabled, the review step is named, plain http is
// described as allowed only with the acknowledgement, and no copy claims HTTPS-only while plain http can be enabled.
import assert from 'node:assert/strict';
import { markup, stateText, enableSummary, builtinNote, isBuiltinServer, removable, permissionText, serviceStateText, serviceSwitch, enabledSwitch } from '../web/mcp-ui.js';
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

const failing = serviceSwitch({ ...service, enabled: false }, async () => { throw new Error('Android refused'); });
await assert.rejects(failing.querySelector('input').click(), /Android refused/);
assert.equal(failing.querySelector('input').checked, false, 'a failed save still reverts the switch to the node state');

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
console.log('MCP admin UI checks passed: disabled state and review copy, enable confirmation, plain-http acknowledgement wording, built-in server identity and no removal, service permission copy, switch roles and labels, node-state reverts');

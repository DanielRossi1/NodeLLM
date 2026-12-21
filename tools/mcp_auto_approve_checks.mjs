// Regression: "Run without asking" copy, request shapes and the "Always allow" flow (approve first, then mark; cancel changes nothing).
import assert from 'node:assert/strict';
import { findServer, alwaysAllowTarget, serverConfirmation, toolConfirmation, switchBody, allowAlways, alwaysAsks, isSensitive, ALWAYS_ASKS_NOTE, SERVER_SCOPE_NOTE, ALWAYS_ASK_TOOLS } from '../web/mcp-auto-approve.js';

const servers = [
  { id: 'builtin', name: 'Built-in tools', sensitiveTools: ['camera_capture', 'microphone_transcribe', 'microphone_level', 'sms_draft', 'calendar_add_event', 'alarm_set', 'timer_set', 'alarm_dismiss'] },
  { id: '5b1d0c2e-0000-4000-8000-000000000001', name: 'docs', sensitiveTools: [] },
];
assert.equal(findServer(servers, 'builtin').id, 'builtin', 'the built-in server answers to its id');
assert.equal(findServer(servers, 'Built-in tools').id, 'builtin', 'and to its name');
assert.equal(findServer(servers, 'docs').name, 'docs');
assert.equal(findServer(servers, 'other'), null, 'an unknown server is not guessed');

assert.deepEqual(alwaysAllowTarget('mcp.call', { server: 'docs', tool: 'search' }), { server: 'docs', tool: 'search' });
assert.equal(alwaysAllowTarget('mcp.call', { server: 'docs', tool: 'resource:read' }), null, 'reads are never marked by name');
assert.equal(alwaysAllowTarget('mcp.call', { server: 'docs', tool: 'prompt:get' }), null);
assert.equal(alwaysAllowTarget('web.search', { query: 'x' }), null, 'only mcp.call gets Always allow');
assert.equal(alwaysAllowTarget('mcp.call', { server: 'docs' }), null, 'a call without a tool name is not markable');

// Sensitive built-in tools never offer "Run without asking" or "Always allow": the node always asks for them.
for (const tool of ALWAYS_ASK_TOOLS) {
  assert.equal(alwaysAllowTarget('mcp.call', { server: 'builtin', tool }), null, `${tool} cannot be marked from an approval card`);
  assert.equal(alwaysAllowTarget('mcp.call', { server: 'Built-in tools', tool }), null, `${tool} by the server name too`);
  assert.equal(alwaysAsks('builtin', tool), true);
}
for (const tool of ['contacts_search', 'location_last_known', 'calendar_events']) assert.ok(isSensitive(servers[0], tool) || ALWAYS_ASK_TOOLS.includes(tool), `${tool} is a private read`);
assert.equal(isSensitive({ id: 'builtin', sensitiveTools: ['future_tool'] }, 'future_tool'), true, 'the node list decides for tools this page does not know');
assert.deepEqual(alwaysAllowTarget('mcp.call', { server: 'builtin', tool: 'sensors_read' }), { server: 'builtin', tool: 'sensors_read' }, 'a harmless built-in tool can still be marked');
assert.deepEqual(alwaysAllowTarget('mcp.call', { server: 'docs', tool: 'camera_capture' }), { server: 'docs', tool: 'camera_capture' }, 'an external server is never sensitive');
assert.equal(isSensitive(servers[1], 'camera_capture'), false);
assert.match(ALWAYS_ASKS_NOTE, /^Always asks: acts on your phone/);
assert.ok(serverConfirmation(servers[0]).text.includes(SERVER_SCOPE_NOTE), 'the built-in server switch says it does not cover phone-acting tools');
assert.ok(!serverConfirmation(servers[1]).text.includes(SERVER_SCOPE_NOTE), 'an external server keeps its plain text');
assert.ok(!toolConfirmation(servers[1], 'search').text.includes('camera'));
assert.equal(switchBody(true), '{"autoApprove":true}');
assert.equal(switchBody(false), '{"autoApprove":false}');

// The Always allow flow with fakes: the node listing, a confirmation, one approval and the mark.
function fakeNode({ confirmAnswer = true, approveFails = false, markFails = false } = {}) {
  const calls = [];
  const client = async (path, options = {}) => {
    calls.push([path, options.method ?? 'GET', options.body]);
    if (path === '/api/admin/mcp') return { servers };
    if (options.method === 'PUT') { if (markFails) throw new Error('node refused'); return {}; }
    throw new Error(`unexpected ${path}`);
  };
  const confirms = [];
  const confirm = async dialog => { confirms.push(dialog); return confirmAnswer; };
  const approve = async () => { calls.push(['approve']); if (approveFails) throw new Error('Approval expired'); };
  return { calls, confirms, run: args => allowAlways({ client, args, approve, confirm }) };
}
const args = { server: 'builtin', tool: 'sensors_read', arguments: '{}' };

let node = fakeNode();
assert.equal(await node.run(args), 'saved');
assert.deepEqual(node.calls.map(([path, method]) => path === 'approve' ? 'approve' : `${method} ${path}`), [
  'GET /api/admin/mcp', 'approve', 'PUT /api/admin/mcp/builtin/tools/sensors_read'], 'approve first, then mark the tool');
assert.equal(node.calls[2][2], '{"autoApprove":true}');
assert.equal(node.confirms.length, 1);

node = fakeNode();
await assert.rejects(node.run({ server: 'builtin', tool: 'camera_capture' }), /cannot be marked/, 'a sensitive tool is refused before anything is approved or saved');
assert.equal(node.calls.filter(([path, method]) => path === 'approve' || method === 'PUT').length, 0, 'nothing is approved or marked for a sensitive tool');

node = fakeNode({ confirmAnswer: false });
assert.equal(await node.run(args), 'cancelled');
assert.equal(node.calls.filter(([path]) => path === 'approve' || path.includes('/tools/')).length, 0, 'a cancelled confirmation changes nothing');

node = fakeNode({ approveFails: true });
await assert.rejects(node.run({ server: 'docs', tool: 'search' }), /Approval expired/);
assert.equal(node.calls.filter(([, method]) => method === 'PUT').length, 0, 'a refused approval never leaves a mark behind');

node = fakeNode({ markFails: true });
await assert.rejects(node.run({ server: 'docs', tool: 'search' }), /Allowed once\. The setting was not saved/, 'the run stays approved and the failed mark is reported');

await assert.rejects(fakeNode().run({ server: 'docs', tool: 'prompt:get' }), /Allow it once instead/, 'reserved reads cannot be marked');
await assert.rejects(fakeNode().run({ server: 'missing', tool: 'search' }), /no longer listed/);

console.log('MCP auto-approve checks passed: server and tool copy, always-ask tools, request bodies, Always allow ordering, cancel and failure paths');

import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import { bind } from '../web/tool-approvals.js';
const node = () => ({ children: [], hidden: true, textContent: '', append(...n) { this.children.push(...n); }, replaceChildren() { this.children = []; this.textContent = ''; } });
const root = node();
globalThis.document = { querySelector: () => root, createElement: () => ({ ...node(), className: '' }) };
globalThis.window = { addEventListener() {}, removeEventListener() {} };
let mode = 'empty';
globalThis.fetch = async path => {
  if (path === '/api/session') return new Response('{"userId":"first"}');
  if (mode === 'fail') return new Response('{"message":"Node unreachable"}', { status: 503 });
  return new Response(JSON.stringify({ approvals: mode === 'empty' ? [] : [{ id: 'a', userId: 'u', clientId: 'c', tool: 'code.run', arguments: {} }] }));
};
await api.connect('test');
const tick = () => new Promise(resolve => setImmediate(resolve));
// Poll timers are captured so the test drives each refresh itself.
const timers = []; globalThis.setTimeout = fn => timers.push(fn); globalThis.clearTimeout = () => {};
const nextPoll = async () => { timers.pop()(); await tick(); await tick(); };
const cleanup = bind(); await tick(); await tick();
assert.equal(root.hidden, true, 'no approvals hides the list');
// Regression: an error is shown (root unhidden); when the same list comes back the stale error is repainted away.
mode = 'fail'; await nextPoll();
assert.equal(root.hidden, false, 'an error unhides the list so it is visible');
assert.match(root.textContent, /Node unreachable/);
mode = 'empty'; await nextPoll();
assert.equal(root.hidden, true, 'recovery with the same (empty) list clears the error');
assert.equal(root.textContent, '', 'the stale error text is gone');
cleanup(); api.disconnect();
console.log('Tool approvals checks passed: error visible, recovery repaints');

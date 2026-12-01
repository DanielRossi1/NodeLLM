import assert from 'node:assert/strict';
import { withSaveLimit, HISTORY_SAVE_LIMIT_MS } from '../web/save-limit.js';
import { liveProjectId } from '../web/chat-project-binding.js';

// a history save that never settles must be reported, never hold the chat busy.
assert.equal(HISTORY_SAVE_LIMIT_MS, 15000);
assert.equal(await withSaveLimit(Promise.resolve(true), 50), true, 'a settled save keeps its result');
const hung = await withSaveLimit(new Promise(() => {}), 20).then(() => 'resolved', error => error.message);
assert.match(hung, /no answer from the node after 0\.02 s/, 'a save that never resolves is reported after the limit');
// Fake timers prove the limit is armed and cleared, without waiting for the real 15 s.
const armed = [];
const timers = { setTimeout: (fn, ms) => { armed.push({ fn, ms }); return armed.length; }, clearTimeout: id => { armed[id - 1].cleared = true; } };
await withSaveLimit(Promise.resolve(1), 15000, timers);
assert.equal(armed[0].ms, 15000);
assert.equal(armed[0].cleared, true, 'the timer is cleared when the save settles');

// Live follow: a checkpoint save that never resolves must not keep follow() pending.
const listeners = [];
globalThis.document = { visibilityState: 'visible', addEventListener: (type, fn) => listeners.push([type, fn]), removeEventListener() {} };
globalThis.window = { addEventListener() {}, removeEventListener() {}, dispatchEvent() {} };
const { follow } = await import('../web/chat-follow.js');
const result = { state: 'COMPLETED', output: 'Final output', events: [], outcome: { reason: 'STOP' } };
const session = {
  async follow(show) {
    show({ state: 'RUNNING', output: 'Partial', events: [] }); // marks the checkpoint dirty
    document.visibilityState = 'hidden';
    for (const [type, fn] of listeners) if (type === 'visibilitychange') fn(); // starts a checkpoint save
    document.visibilityState = 'visible';
    return result;
  },
};
const answer = { type: 'assistant', text: '' };
const paints = [];
const pending = follow(session, answer, { messages: [answer], toolRun: false, active: () => true, persist: () => new Promise(() => {}), paint: () => paints.push(answer.text) });
const outcome = await Promise.race([pending.then(() => 'returned'), new Promise(resolve => setTimeout(() => resolve('hung'), 300))]);
assert.equal(outcome, 'returned', 'follow() returns even when the history save never resolves');
assert.equal(answer.text, 'Final output');

// Project binding: a chat whose project was deleted is saved without projectId.
const client = projects => async path => { assert.equal(path, '/api/projects'); return { projects }; };
assert.equal(await liveProjectId(client([{ id: 'p1' }]), 'p1'), 'p1');
assert.equal(await liveProjectId(client([{ id: 'p2' }]), 'p1'), null, 'deleted project is not sent');
assert.equal(await liveProjectId(client([]), null), null);
console.log('Chat save limit checks passed: hung saves are reported, follow returns, deleted projects are not sent');

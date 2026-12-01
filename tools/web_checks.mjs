import assert from 'node:assert/strict';
import { JobSession } from '../web/job-session.js';

let resolveSubmission;
const calls = [];
const session = new JobSession(async (path, options = {}) => {
  calls.push([path, options.method || 'GET']);
  if (options.method === 'POST') return new Promise(resolve => { resolveSubmission = resolve; });
  if (options.method === 'DELETE') return { cancelled: true };
  return { state: 'CANCELLED', output: '' };
});
const submitting = session.submit({ prompt: 'test' });
await session.cancel(); // Reset/stop while admission is still pending.
assert.deepEqual(calls, [['/api/jobs', 'POST']]);
resolveSubmission({ id: 'delayed' });
await submitting;
assert.deepEqual(calls[1], ['/api/jobs/delayed', 'DELETE']);
assert.equal((await session.read()).state, 'CANCELLED');
const count = calls.length;
await session.cancel();
assert.equal(calls.length, count); // A terminal job needs no further cancellation.

let deletes = 0;
const disconnected = new JobSession(async (_, options = {}) => {
  if (options.method === 'POST') return { id: 'lost' };
  if (options.method === 'DELETE') { deletes++; throw new Error('network unavailable'); }
  throw new Error('poll failed');
});
await disconnected.submit({ prompt: 'test' });
await assert.rejects(() => disconnected.read(), /poll failed/);
await assert.rejects(() => disconnected.cancel(), /network unavailable/);
assert.equal(disconnected.id, 'lost');
assert.equal(disconnected.done, false);
assert.equal(deletes, 1);
console.log('Web session checks passed: deferred stop, captured client, terminal state, actionable cancellation failure');

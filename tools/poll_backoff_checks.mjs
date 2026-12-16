import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {throttleDelay, pollTimer} from '../web/poll-backoff.js';

// Only 429 is retried; every other error is rethrown by the callers.
const failure = (status, retryAfter = undefined, attempt = 0) => [Object.assign(new Error('x'), {status, retryAfter}), attempt];
assert.equal(throttleDelay(...failure(500)), null);
assert.equal(throttleDelay(new Error('network')), null);
assert.equal(throttleDelay(...failure(429, '7')), 7000);
assert.equal(throttleDelay(...failure(429, null)), 1000);
assert.equal(throttleDelay(...failure(429, '2', 1)), 4000);
assert.equal(throttleDelay(...failure(429, '2', 9)), 16000);
assert.equal(throttleDelay(...failure(429, '600', 3)), 30000);

// The shared poll timer: a hidden page does not refresh, a visible page refreshes at once, dispose removes every trace.
const listeners = new Set();
const doc = { hidden: false, addEventListener: (type, fn) => listeners.add(fn), removeEventListener: (type, fn) => listeners.delete(fn) };
globalThis.document = doc;
const show = visible => { doc.hidden = !visible; for (const fn of [...listeners]) fn(); };
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
let runs = 0;
const poll = pollTimer(() => { runs++; });
poll.arm(5); await wait(20);
assert.equal(runs, 1, 'a visible page refreshes when the timer fires');
doc.hidden = true; poll.arm(5); await wait(20);
assert.equal(runs, 1, 'a page hidden when armed does not refresh');
show(true);
assert.equal(runs, 2, 'becoming visible refreshes at once');
poll.arm(50); doc.hidden = true; await wait(80);
assert.equal(runs, 2, 'a timer that fires while hidden is held');
show(true);
assert.equal(runs, 3, 'a held timer refreshes when the page is visible again');
show(false); show(true);
assert.equal(runs, 3, 'a visible page that stays visible does not refresh again');
poll.clear(); poll.arm(5); await wait(20);
assert.equal(runs, 4, 'clear and arm still schedule one refresh');
poll.dispose();
assert.equal(listeners.size, 0, 'dispose removes the visibility listener');
poll.arm(5); await wait(20); show(true);
assert.equal(runs, 4, 'a disposed poller never refreshes again');

// Every poller uses the shared timer and keeps no private timer or hidden-page branch.
for (const file of ['status-page', 'models-page', 'tool-approvals', 'node-settings-state', 'admin-state']) {
  const source = readFileSync(new URL(`../web/${file}.js`, import.meta.url), 'utf8');
  assert.match(source, /pollTimer\(/, `${file} uses the shared poll timer`);
  assert.doesNotMatch(source, /setTimeout\(refresh|document\.hidden/, `${file} has no private timer or hidden-page branch`);
}
console.log('Poll backoff checks passed: 429 honoured with Retry-After, exponential backoff capped at 30 s, other errors rethrown; shared poll timer pauses while hidden and refreshes when visible');

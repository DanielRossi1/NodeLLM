import assert from 'node:assert/strict';
import { pollPause } from '../web/poll-backoff.js';

// Regression: the 400 ms run follower must not keep polling while the page is hidden.
const listeners = new Set();
const doc = { hidden: true, addEventListener: (name, fn) => name === 'visibilitychange' && listeners.add(fn), removeEventListener: (name, fn) => listeners.delete(fn) };
let resolved = 0;
const hiddenWait = pollPause(5, 200, doc).then(() => resolved++);
await new Promise(resolve => setTimeout(resolve, 60));
assert.equal(resolved, 0, 'a hidden page does not poll at the visible interval');
doc.hidden = false; listeners.forEach(fn => fn());
await hiddenWait;
assert.equal(resolved, 1, 'returning to the page resumes at once');
assert.equal(listeners.size, 0, 'the visibility listener is removed');
const started = Date.now(); await pollPause(20, 5000, doc); assert.ok(Date.now() - started < 1000, 'a visible page waits only the short interval');
doc.hidden = true; await pollPause(5, 30, doc); assert.equal(listeners.size, 0, 'the hidden wait also ends by its own timeout, so a closing session never hangs');
console.log('Poll pause checks passed: slow while hidden, immediate resume');

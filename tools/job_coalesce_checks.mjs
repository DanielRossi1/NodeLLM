import assert from 'node:assert/strict';
import {pushUpdates, COALESCE_MS} from '../web/job-session.js';
// Fake clock: timers fire only when the test advances time, so the 50 ms window is checked exactly.
let time = 1000; const timers = [];
const clock = { now: () => time, set: (fn, ms) => { const t = { fn, at: time + ms, live: true }; timers.push(t); return t; }, clear: t => { t.live = false; } };
const advance = ms => { time += ms; for (const t of timers) if (t.live && t.at <= time) { t.live = false; t.fn(); } };
const run = async deltas => {
  const shown = []; time = 1000; timers.length = 0;
  const push = pushUpdates(async () => ({ state: 'QUEUED', output: '' }), value => shown.push(`${value.state}:${value.output}`), () => true, clock);
  for (const [wait, delta] of deltas) { advance(wait); push.receive(delta); await Promise.resolve(); }
  await push.settled(); return shown;
};
assert.equal(COALESCE_MS, 50);
// First delta is immediate; deltas inside the window are held and shown together by the trailing timer.
let out = await run([[0, {state:'RUNNING', text:'a'}], [10, {state:'RUNNING', text:'b'}], [10, {state:'RUNNING', text:'c'}], [40, {state:'RUNNING', text:'d'}]]);
assert.deepEqual(out, ['RUNNING:a', 'RUNNING:abc', 'RUNNING:abcd'], 'coalesced to one repaint per 50 ms, no text lost');
// A fast stream of 100 tokens at 2 ms paints about once per 50 ms, not per token.
out = await run([[0, {state:'RUNNING', text:'t'}], ...Array.from({length: 99}, () => [2, {state:'RUNNING', text:'t'}])]);
assert.ok(out.length >= 4 && out.length <= 8 && out.at(-1) === `RUNNING:${'t'.repeat(100)}`, `paints=${out.length}`);
// The terminal delta is never held back and carries the whole text.
out = await run([[0, {state:'RUNNING', text:'x'}], [5, {state:'RUNNING', text:'y'}], [5, {state:'COMPLETED', text:'z'}]]);
assert.deepEqual(out, ['RUNNING:x', 'COMPLETED:xyz'], 'terminal delta flushes at once, held state replaced');
// A held delta is flushed by settled() when the channel closes without a terminal delta.
out = await run([[0, {state:'RUNNING', text:'p'}], [5, {state:'RUNNING', text:'q'}]]);
assert.deepEqual(out, ['RUNNING:p', 'RUNNING:pq']);
// Queued deltas re-read the job at once and flush a held running update first.
out = await run([[0, {state:'RUNNING', text:'r'}], [5, {state:'RUNNING', text:'s'}], [1, {state:'QUEUED', text:''}]]);
assert.deepEqual(out, ['RUNNING:r', 'RUNNING:rs', 'QUEUED:rs']);
// After a long gap the next delta is immediate again.
out = await run([[0, {state:'RUNNING', text:'a'}], [500, {state:'RUNNING', text:'b'}]]);
assert.deepEqual(out, ['RUNNING:a', 'RUNNING:ab']);
console.log('Job coalescing checks passed: 50 ms window, first/terminal immediate, trailing flush, queued re-read, long-gap immediate');

// Thread tuning status on the master's Models page: wording for each state, reasons never raw, text never HTML.
import assert from 'node:assert/strict';
const { describe, render, evidenceLine } = await import('../web/model-threads.js');
const tuned = { state: 'tuned', decode: 4, batch: 4, measuredAtMillis: Date.UTC(2026, 10, 22), stopReason: 'complete' };
assert.match(describe(tuned, true), /^Threads: auto-tuned — decode 4, prompt 4 \(measured Nov 22, 2026\)$/);
assert.equal(describe(null, true), 'Threads: not tuned yet. The test runs when the phone is idle, after the model is ready.');
assert.equal(describe({ state: 'not-measured', stopReason: 'thermal:status' }, true),
  'Threads: not tuned yet. The last test stopped: the phone was too hot (thermal status SEVERE). It runs again after the next model load, or use Re-tune threads.');
assert.equal(describe({ state: 'not-measured', stopReason: 'low-memory' }, true).includes('free memory fell below'), true, 'low memory has its own reason');
assert.equal(describe({ state: 'not-measured', stopReason: 'error' }, true).includes('unexpected error'), true, 'an error is said in plain words');
assert.equal(describe({ state: 'not-measured', stopReason: 'model-changed' }, true).includes('another model was loaded'), true, 'a model change is explained');
assert.equal(describe({ state: 'not-measured', stopReason: 'error' }, true).includes('pending'), false, 'no status says pending');
assert.equal(describe({ state: 'not-measured', stopReason: 'yielded' }, true).includes('a chat or API request arrived'), true);
assert.equal(describe({ state: 'measuring' }, true), 'Threads: tuning in progress; chat and API requests take priority');
assert.equal(describe(tuned, false), 'Threads: manual (the CPU threads value in this preset)', 'manual presets are not described as tuned');
assert.equal(describe({ state: 'not-measured', stopReason: '<img src=x>' }, true).includes('<img'), true, 'unknown reasons are shown as text');

// Minimal DOM: records what is written and whether a button handler is attached.
class Node {
  constructor(tag) { this.tagName = tag; this.children = []; this.dataset = {}; this.isConnected = true; this.textContent = ''; this.className = ''; this.type = ''; this.disabled = false; this.innerHTML = ''; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren() { this.children = []; }
}
globalThis.document = { createElement: tag => new Node(tag) };
const root = new Node('div');
let calls = 0;
render(root, tuned, true, async () => { calls++; });
assert.equal(root.children.length, 2, 'status line and re-tune button');
assert.equal(root.children[0].textContent, describe(tuned, true));
assert.equal(root.children[1].textContent, 'Re-tune threads');
await root.children[1].onclick();
assert.equal(calls, 1, 'the button calls the master re-tune once');
render(root, tuned, true, async () => { calls++; });
assert.equal(root.children.length, 2, 'an unchanged stamp is not rendered again');
render(root, { state: 'measuring' }, true, async () => {});
assert.equal(root.children.length, 1, 'no re-tune while a measurement is running');
render(new Node('div'), tuned, false, async () => {});
const measured = { state: 'tuned', decode: 4, batch: 4, measuredAtMillis: 0, stopReason: 'complete', evidence: [
  { phase: 'decode', threads: 1, median: 6.35, accepted: true }, { phase: 'decode', threads: 2, median: 8.03, accepted: true },
  { phase: 'decode', threads: 4, median: 8.72, accepted: true }, { phase: 'batch', threads: 4, median: 45.9, accepted: true },
  { phase: 'batch', threads: 2, median: 0, accepted: false, reason: 'noisy' }] };
assert.equal(evidenceLine(measured), 'decode: 1→6.3, 2→8.0, 4→8.7 tok/s; prompt: 4→45.9, 2→rejected (noisy) tok/s', 'evidence lists every candidate');
assert.equal(evidenceLine({ state: 'not-measured', lastAttempt: [{ phase: 'decode', threads: 4, median: 0, accepted: false, reason: 'invalid sample' }] }),
  'decode: 4→rejected (invalid sample) tok/s', 'a skipped attempt shows its candidates');
assert.equal(evidenceLine(null), '', 'no evidence without a sweep');
assert.equal(describe({ state: 'not-measured', stopReason: 'sanity:not-faster-than-default' }, true).includes('no candidate was clearly faster'), true, 'sanity reasons are readable');
const evidenceRoot = new Node('div');
render(evidenceRoot, measured, true, async () => {});
assert.equal(evidenceRoot.children[1].textContent.startsWith('Evidence (decode: 1→6.3'), true, 'the details line carries the evidence');
assert.equal(evidenceRoot.children[1].title, evidenceLine(measured), 'the tooltip has the same evidence');
// phone: the tuner's composite reason was shown as "decode:budget;batch:budget". Plain words only, phases named once.
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:budget;batch:budget' }, true),
  'Threads: not tuned yet. The last test stopped: ran out of time before every option was measured (generation and prompt). It runs again after the next model load, or use Re-tune threads.');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:complete;batch:budget' }, true).includes('generation finished; prompt ran out of time'), true, 'different phase reasons are listed');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:no-accepted;batch:skipped' }, true).includes('generation no option gave a stable result; prompt was skipped'), true, 'every phase reason is in words');
for (const stop of ['decode:budget;batch:budget', 'decode:few-candidates;batch:skipped', 'decode:lower-without-advantage;batch:complete'])
  for (const code of ['decode:', 'batch:', 'budget;', 'few-candidates', 'no-accepted', 'lower-without', 'complete;'])
    assert.equal(describe({ state: 'not-measured', stopReason: stop }, true).includes(code), false, `no tuner code ${code} in ${stop}`);
console.log('Model threads checks passed: states, reasons as text, re-tune action');

// Thread tuning status on the master's Models page: wording for each state, reasons never raw, text never HTML.
import assert from 'node:assert/strict';
const { describe, render, evidenceLine } = await import('../web/model-threads.js');
// Local-time constructors keep the expected text the same in every time zone.
const tuned = { state: 'tuned', decode: 4, batch: 4, measuredAtMillis: new Date(2026, 10, 22, 9, 45).getTime(), stopReason: 'complete' };
assert.match(describe(tuned, true), /^Threads: auto-tuned — decode 4, prompt 4 \(measured Nov 22, 2026, 09:45\)$/);
// Two measurements on the same day must not read the same: the time of day tells them apart.
const morning = describe({ ...tuned, measuredAtMillis: new Date(2026, 11, 16, 9, 45).getTime() }, true);
const afternoon = describe({ ...tuned, measuredAtMillis: new Date(2026, 11, 16, 14, 5).getTime() }, true);
assert.notEqual(morning, afternoon, 'same-day measurements render different text');
assert.match(morning, /measured Dec 16, 2026, 09:45\)$/, 'hours are 24 h and zero-padded');
assert.match(afternoon, /measured Dec 16, 2026, 14:05\)$/, 'afternoon times keep the minutes padded');
// A tuned entry without a measurement time omits the date instead of printing "Invalid Date".
const undated = describe({ state: 'tuned', decode: 4, batch: 4, stopReason: 'complete' }, true);
assert.equal(undated, 'Threads: auto-tuned — decode 4, prompt 4', 'no date when the time is missing');
assert.equal(undated.includes('Invalid Date'), false, 'no Invalid Date text');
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
  setAttribute(name, value) { this[`attr:${name}`] = value; }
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
// On the GPU CPU threads do not change speed: the button is disabled and the tooltip says why; on the CPU it works as before.
const { GPU_RETUNE_REASON } = await import('../web/model-threads.js');
const gpuRoot = new Node('div'); let gpuCalls = 0;
render(gpuRoot, tuned, true, async () => { gpuCalls++; }, 'GPU');
const gpuButton = gpuRoot.children[1];
assert.equal(gpuButton.textContent, 'Re-tune threads'); assert.equal(gpuButton.disabled, true); assert.equal(gpuButton.title, GPU_RETUNE_REASON);
assert.match(GPU_RETUNE_REASON, /GPU/); await gpuButton.onclick(); assert.equal(gpuCalls, 0, 'a disabled button never calls the re-tune');
const cpuRoot = new Node('div');
render(cpuRoot, tuned, true, async () => {}, 'CPU');
assert.equal(cpuRoot.children[1].disabled, false); assert.equal(cpuRoot.children[1].title, undefined);
render(gpuRoot, tuned, true, async () => {}, 'CPU'); assert.equal(gpuRoot.children[1].disabled, false, 'switching back to CPU re-renders the button');
const measured = { state: 'tuned', decode: 4, batch: 4, measuredAtMillis: 0, stopReason: 'complete', evidence: [
  { phase: 'decode', threads: 1, median: 6.35, accepted: true }, { phase: 'decode', threads: 2, median: 8.03, accepted: true },
  { phase: 'decode', threads: 4, median: 8.72, accepted: true }, { phase: 'batch', threads: 4, median: 45.9, accepted: true },
  { phase: 'batch', threads: 2, median: 0, accepted: false, reason: 'noisy' }] };
assert.equal(evidenceLine(measured), 'decode: 1→6.3, 2→8.0, 4→8.7 tok/s; prompt: 4→45.9, 2→rejected (noisy) tok/s', 'evidence lists every candidate');
assert.equal(evidenceLine({ state: 'not-measured', lastAttempt: [{ phase: 'decode', threads: 4, median: 0, accepted: false, reason: 'invalid sample' }] }),
  'decode: 4→rejected (invalid sample) tok/s', 'a skipped attempt shows its candidates');
assert.equal(evidenceLine(null), '', 'no evidence without a sweep');
assert.equal(describe({ state: 'not-measured', stopReason: 'sanity:not-faster-than-default' }, true).includes('no candidate was clearly faster'), true, 'sanity reasons are readable');
for (const [stop, phrase] of [['topology-unreadable', 'core layout could not be read'], ['memory-pressure', 'free memory fell sharply'], ['no-room-for-context', 'context could not be allocated']])
  assert.equal(describe({ state: 'not-measured', stopReason: stop }, true).includes(phrase), true, `${stop} is explained in words`);
for (const stop of ['topology-unreadable', 'memory-pressure', 'no-room-for-context', 'decode:budget;batch:few-candidates', 'decode:lower-without-advantage;batch:skipped'])
  for (const code of ['topology-unreadable', 'memory-pressure', 'no-room-for-context', 'budget;', 'few-candidates', 'lower-without', 'decode:', 'batch:'])
    assert.equal(describe({ state: 'not-measured', stopReason: stop }, true).includes(code), false, `no raw tuner code ${code} in ${stop}`);
const evidenceRoot = new Node('div');
render(evidenceRoot, measured, true, async () => {});
assert.equal(evidenceRoot.children[1].textContent.startsWith('Evidence (decode: 1→6.3'), true, 'the details line carries the evidence');
assert.equal(evidenceRoot.children[1].title, evidenceLine(measured), 'the tooltip has the same evidence');
// phone: the tuner's composite reason was shown as "decode:budget;batch:budget". Plain words only, phases named once.
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:budget;batch:budget' }, true),
  'Threads: not tuned yet. The last test stopped: ran out of time before every option was measured (generation and prompt). It runs again after the next model load, or use Re-tune threads.');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:complete;batch:budget' }, true).includes('generation: finished; prompt: ran out of time'), true, 'different phase reasons are listed');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:few-candidates;batch:budget' }, true).includes('generation: too few options could be measured; prompt: ran out of time before every option was measured'), true, 'each phase clause names its phase and reads as a sentence');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:no-accepted;batch:skipped' }, true).includes('generation: no option gave a stable result; prompt: was skipped'), true, 'every phase reason is in words');
for (const stop of ['decode:budget;batch:budget', 'decode:few-candidates;batch:skipped', 'decode:lower-without-advantage;batch:complete'])
  for (const code of ['decode:', 'batch:', 'budget;', 'few-candidates', 'no-accepted', 'lower-without', 'complete;'])
    assert.equal(describe({ state: 'not-measured', stopReason: stop }, true).includes(code), false, `no tuner code ${code} in ${stop}`);
// Free-RAM wait: the sentence carries the same MiB values the status reports, floored; a measuring sweep without a wait stays "tuning in progress".
const waiting = { state: 'measuring', waiting: { reason: 'memory-wait', availableBytes: 2_200 * 1024 * 1024 + 900_000, requiredBytes: 2_048 * 1024 * 1024 } };
assert.equal(describe(waiting, true), 'Threads: auto-tune is waiting for free memory (2200 MiB free, needs 2048 MiB). Chat and downloads are not affected.');
// Thermal wait: the phone is too hot to start; the band is named when the device reports it, and the wait never reads as a failure.
assert.equal(describe({ state: 'measuring', waiting: { reason: 'thermal-wait', band: 'HOT', cpuCelsius: 71 } }, true),
  'Waiting for the phone to cool down (thermal band HOT). The test runs when it is cooler.');
assert.equal(describe({ state: 'measuring', waiting: { reason: 'thermal-wait', band: null, cpuCelsius: null } }, true),
  'Waiting for the phone to cool down. The test runs when it is cooler.', 'the band is optional');
assert.equal(describe({ state: 'measuring' }, true), 'Threads: tuning in progress; chat and API requests take priority');
assert.equal(describe({ state: 'measuring', waiting: { reason: 'other', availableBytes: 1, requiredBytes: 2 } }, true), 'Threads: tuning in progress; chat and API requests take priority');
// A kept sweep names the threads in use and its reason; without the kept counts the older "not tuned yet" wording stays.
assert.equal(describe({ state: 'not-measured', stopReason: 'thermal:end', kept: { decode: 3, batch: 2 } }, true),
  'Threads: kept 3 threads, prompt 2 (the CPU reached 80 °C at the end of a test run). It runs again after the next model load, or use Re-tune threads.');
assert.equal(describe({ state: 'not-measured', stopReason: 'decode:budget;batch:budget', kept: { decode: 4, batch: 4 } }, true),
  'Threads: kept 4 threads (ran out of time before every option was measured (generation and prompt)). It runs again after the next model load, or use Re-tune threads.');
assert.equal(describe({ state: 'tuned', decode: 3, batch: 4, measuredAtMillis: 0, stopReason: 'complete', kept: { decode: 4, batch: 4 } }, true).startsWith('Threads: auto-tuned — decode 3, prompt 4'), true, 'a tuned result shows its chosen threads');
assert.equal(describe({ state: 'not-measured', stopReason: 'memory:below-required', kept: { decode: 4, batch: 4 } }, true),
  'Threads: kept 4 threads (free memory stayed below what the test needs for 10 minutes (low memory)). It runs again after the next model load, or use Re-tune threads.');
console.log('Model threads checks passed: states, reasons as text, re-tune action, free-memory wait, thermal wait');

// Regression: the preset editor passed no loaded device (Re-tune stayed enabled on the GPU) and a rejected retune was an unhandled rejection.
{
  const vm = await import('node:vm'); const { readFile } = await import('node:fs/promises');
  class El {
    constructor(tag) { Object.assign(this, { tagName: tag, children: [], dataset: {}, listeners: {}, textContent: '', value: '' }); }
    append(...n) { for (const x of n) { x.parent = this; this.children.push(x); } }
    replaceChildren(...n) { this.children = []; this.append(...n); }
    querySelector(tag) { const all = n => [n, ...n.children.flatMap(all)]; return all(this).slice(1).find(n => n.tagName === tag) ?? null; }
    setAttribute() {} addEventListener(t, l) { this.listeners[t] = l; }
    get isConnected() { return true; }
  }
  const all = n => [n, ...n.children.flatMap(all)];
  const context = vm.createContext({ console, document: { createElement: tag => new El(tag) } });
  const cache = new Map();
  const load = async name => {
    if (cache.has(name)) return cache.get(name);
    const m = name === 'model-cache.js'
      ? new vm.SyntheticModule(['controls'], function () { this.setExport('controls', () => ({ cache: { value: 'F16' }, valueCache: { value: '' }, changed: () => false, rebase() {} })); }, { context })
      : new vm.SourceTextModule(await readFile(new URL(`../web/${name}`, import.meta.url), 'utf8'), { context, identifier: name });
    cache.set(name, m); return m;
  };
  const preset = await load('model-preset.js'); await preset.link(s => load(s.replace('./', ''))); await preset.evaluate();
  for (const [device, retuneDisabled] of [['GPU', true], ['CPU', false]]) {
    const root = new El('div'); root.connected = true; let fail = true;
    const client = async (path, options = {}) => {
      if (path.endsWith('/preset')) return { contextSize: 2048, threads: 2, systemPrompt: '', generation: {}, automaticThreads: true };
      if (path.endsWith('/retune')) { if (fail) throw new Error('Retune refused: busy'); return {}; }
      return { threadTuning: { state: 'tuned', decode: 2, batch: 2, measuredAtMillis: 0, stopReason: 'complete' }, inferenceDevice: { active: device } };
    };
    preset.namespace.editor(root, 'm', client, () => true, () => true, {}, () => null);
    const details = root.children[0]; details.open = true; await details.ontoggle();
    const button = all(root).find(n => n.tagName === 'button' && n.textContent === 'Re-tune threads');
    assert.equal(!!button.disabled, retuneDisabled, `${device}: Re-tune state follows the loaded device`);
    if (!retuneDisabled) {
      await button.onclick();
      const alert = all(root).find(n => n.className === 'error small');
      assert.equal(alert.textContent, 'Retune refused: busy', 'a rejected retune shows the server message instead of an unhandled rejection');
    }
  }
}

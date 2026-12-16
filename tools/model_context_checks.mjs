import assert from 'node:assert/strict';
import { create, measured, compact } from '../web/model-context.js';
class Element {
  children = []; dataset = {}; attributes = {}; textContent = ''; value = 0; listeners = {};
  constructor(tag) { this.tagName = tag; }
  addEventListener(type, listener) { this.listeners[type] = listener; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(key, value) { this.attributes[key] = value; }
  fire(type) { this.listeners[type]?.(); }
}
globalThis.document = { createElement: tag => new Element(tag) };
const text = item => item.textContent + (item.children ?? []).map(text).join('');
const MIB = 2 ** 20;
const row = (context, placement, extra = {}) => ({ context, placement, residentWeightsBytes: 1000 * MIB, streamedWeightsBytes: 0, kvBytes: 100 * MIB, marginBytes: 512 * MIB, budgetBytes: 3000 * MIB, maximumTokens: context / 2, reason: null, ...extra });
const data = (rows, over = {}) => ({ minimum: rows[0].context, maximum: rows.at(-1).context, default: rows[1].context, minimumReason: 'Fixed instructions about 1204 tokens, plus 256 for an answer.',
  maximumReason: "The model's trained context length.", kvFormat: 'F16', savedManual: false, fixedPromptEstimated: true, fixedPromptTokens: 1204, loaded: false, rows, ...over });
const rows = [row(2048, 'RAM'), row(4096, 'RAM'), row(8192, 'STREAMED', { residentWeightsBytes: 862 * MIB, streamedWeightsBytes: 8000 * MIB }), row(16384, 'IMPOSSIBLE', { reason: 'Not enough free RAM.' })];
const calls = []; let payload = data(rows);
const slider = create('m1', async path => { calls.push(path); return payload; });
let changes = 0; slider.onChange = () => changes++;
assert.equal(slider.body(), null, 'No data yet: nothing is sent');
await slider.refresh(true);
const find = (item, name) => (item.className ?? '').split(' ').includes(name) ? item : (item.children ?? []).map(child => find(child, name)).find(Boolean);
const input = find(slider.node, 'model-context-panel').children[1], line = find(slider.node, 'model-context-line'), panel = find(slider.node, 'model-context-panel');
const infoButton = find(slider.node, 'model-context-info'), noteText = find(slider.node, 'model-context-note');
assert.deepEqual(['2K', '4K', '8K', '16K', '128K', '1M', '1.5K', '512'].slice(0, 5), [2048, 4096, 8192, 16384, 131072].map(compact), 'Compact token labels');
assert.equal(compact(1048576), '1M'); assert.equal(compact(1536), '1.5K'); assert.equal(compact(512), '512');
assert.deepEqual(calls, ['/api/admin/models/m1/context-choice']);
assert.equal(input.type, 'range'); assert.equal(input.min, 0); assert.equal(input.max, 3); assert.equal(input.value, 1, 'Default position comes from the planner');
assert.equal(line.textContent, 'Context 4K · All in RAM', 'Collapsed state is one compact line'); assert.equal(panel.hidden, true); assert.equal(line.attributes['aria-expanded'], 'false');
line.fire('click'); assert.equal(panel.hidden, false, 'Tapping the line opens the slider'); assert.equal(line.attributes['aria-expanded'], 'true');
const ends = find(slider.node, 'model-context-ends'); assert.deepEqual(ends.children.map(item => item.textContent), ['2K', '16K'], 'Compact labels at both ends');
assert.equal(noteText.hidden, true, 'The long explanation is behind the i button'); infoButton.fire('click'); assert.equal(noteText.hidden, false);
assert(noteText.textContent.includes('1204') && noteText.textContent.includes('Lowest 2,048 tokens') && noteText.textContent.includes('Highest 16,384') && noteText.textContent.includes('estimates') && noteText.textContent.includes('estimated from the text'), noteText.textContent);
assert(text(slider.node).includes('4,096 tokens'), 'Exact value in the readout'); assert(text(slider.node).includes('Estimate:'), 'Preview is labelled as an estimate');
assert.equal(slider.body(), null, 'Untouched Automatic keeps its preset');
input.value = 2; input.fire('input');
assert(text(slider.node).includes('Streaming from storage — slower') && text(slider.node).includes('7.81 GiB streamed') && text(slider.node).includes('weights 862 MiB in RAM')); assert.equal(line.textContent, 'Context 8K · Streaming — slower');
assert.deepEqual(slider.body(), { contextSize: 8192 }); assert.equal(slider.blocked(), false);
input.value = 3; input.fire('input');
assert.equal(slider.blocked(), true, 'Load is disabled when nothing can run'); assert(text(slider.node).includes('Cannot run at this size') && text(slider.node).includes('Not enough free RAM.') && line.textContent === 'Context 16K · Cannot run');
assert(changes >= 2, 'The owner hears about each change');
// A refresh keeps the user's position (same window), even if the table changed.
payload = data(rows, { default: 2048 }); await slider.refresh(true); assert.equal(input.value, 3);
// A saved manual context is sent even before the slider moves; the default is the saved value.
const manual = create('m2', async () => data(rows, { default: 4096, savedManual: true })); await manual.refresh(true);
assert.deepEqual(manual.body(), { contextSize: 4096 });
// A counted prompt is labelled as counted; a loaded model starts at the window in use (no saved manual preset).
const counted = create('m4', async () => data(rows, { fixedPromptEstimated: false, fixedPromptTokens: 1209, loaded: true, loadedContext: 8192, default: 2048 })); await counted.refresh(true);
assert(text(counted.node).includes("counted with this model's tokenizer") && counted.row().context === 8192, 'Loaded start and counted prompt');
// A trained length far above the old 32K cap: the slider reaches it and labels it compactly.
const big = create('m5', async () => data([row(2048, 'RAM'), row(131072, 'IMPOSSIBLE', { reason: 'KV too big.' })], { maximum: 131072, default: 2048 })); await big.refresh(true);
assert.equal(find(big.node, 'model-context-ends').children[1].textContent, '128K');
// A failed fetch leaves Load usable (the engine still plans and refuses with its own message).
const broken = create('m3', async () => { throw new Error('offline'); }); await broken.refresh(true);
assert.equal(broken.blocked(), false); assert.equal(broken.body(), null);
// A failed fetch says so in one short English line, the control can be tapped to retry, and repeated polls keep one message.
const flakyCalls = []; let offline = true;
const flaky = create('m6', async path => { flakyCalls.push(path); if (offline) throw new Error('connection refused'); return data(rows); });
const flakyLine = find(flaky.node, 'model-context-line'), flakyError = find(flaky.node, 'error'), flakyPanel = find(flaky.node, 'model-context-panel');
const settle = () => new Promise(resolve => setTimeout(resolve, 0));
await flaky.refresh(true);
assert.equal(flakyLine.disabled, false, 'A failed fetch leaves the control tappable for a retry');
assert.equal(flakyLine.textContent, 'Context unavailable · tap to retry');
assert.equal(flakyError.hidden, false, 'The failure is shown');
assert.equal(flakyError.textContent, 'Could not load the context choices (connection refused). Tap Context to retry.');
const firstMessage = flakyError.textContent;
await flaky.refresh(false); assert.equal(flakyCalls.length, 1, 'An unforced poll inside the refresh interval does not fetch again');
await flaky.refresh(true); assert.equal(flakyError.textContent, firstMessage, 'Repeated failures keep the same single message');
assert.equal(flakyLine.textContent, 'Context unavailable · tap to retry');
offline = false; flakyLine.fire('click'); await settle();
assert.equal(flakyCalls.length, 3, 'Tapping the unavailable control retries the fetch');
assert.equal(flakyError.hidden, true, 'A successful retry clears the message');
assert.equal(flakyPanel.hidden, true, 'The retry does not open the panel');
assert(flakyLine.textContent.startsWith('Context 4K'), flakyLine.textContent);
// An empty answer is a failure too, not a silent no-op.
const empty = create('m7', async () => ({ rows: [] })); await empty.refresh(true);
assert.equal(find(empty.node, 'model-context-line').disabled, false);
assert.equal(find(empty.node, 'error').hidden, false, 'An empty answer is reported');
// Measured numbers after load are labelled as measured.
const note = measured({ engineMemory: { contextSize: 8192, weightsBufferBytes: 862 * MIB, kvBufferBytes: 28 * MIB }, weightLoad: { loadMode: 'EXPERT_MAP' } });
assert(note.textContent.startsWith('Measured after load: 8,192 tokens') && note.textContent.includes('streamed from storage'));
assert.equal(measured({ engineMemory: {} }), null);
console.log('Model context slider checks passed: range, tooltip, default, preview labels, disabled Load, manual context, measured line');

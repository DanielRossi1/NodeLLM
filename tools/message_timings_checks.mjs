// Phone timings block: every measured count is listed with its label; LAN browsers and missing counts show nothing.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
class El {
  constructor(tag) { this.tag = tag; this.children = []; this.className = ''; this.open = false; this.ownText = ''; }
  set textContent(value) { this.ownText = String(value); this.children = []; }
  get textContent() { return this.ownText + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  querySelector(selector) { return this.children.find(child => child.className === selector.slice(1)) ?? null; }
  remove() { this.removed = true; }
}
setGlobal('document', { createElement: tag => new El(tag) });
const phone = { origin: 'https://nodellm.local' };
setGlobal('location', phone);
const { timingDetails } = await import('../web/message-timings.js');
const lines = (root) => root.children.find(child => child.className === 'message-timings')?.children.filter(child => child.tag === 'p').map(child => child.textContent) ?? [];

const root = new El('div');
timingDetails(root, { timings: { prefillMs: 1200, decodeMs: 800, promptTokens: 2300, reusedTokens: 900, turns: 2 } });
assert.deepEqual(lines(root), [
  'Prompt processing: 1.2 s', 'Answer generation: 0.8 s', 'Prompt tokens, all model turns: 2300',
  'Prompt tokens reused from cache: 900', 'Model turns: 2',
]);

const legacy = new El('div');
timingDetails(legacy, { timings: { prefillMs: 500 } });
assert.deepEqual(lines(legacy), ['Prompt processing: 0.5 s']);

// Decode speed: generated tokens (answer and reasoning) over the decode time; shown only when both counts exist.
const measured = new El('div');
timingDetails(measured, { timings: { prefillMs: 1200, decodeMs: 800, completionTokens: 40, reasoningTokens: 12, turns: 1 } });
assert.deepEqual(lines(measured), [
  'Prompt processing: 1.2 s', 'Answer generation: 0.8 s', 'Generated tokens, answer and reasoning: 40',
  'Reasoning tokens: 12', 'Model turns: 1', 'Decode: 50.0 tok/s',
]);
const noDecode = new El('div');
timingDetails(noDecode, { timings: { completionTokens: 40, decodeMs: 0 } });
assert.equal(lines(noDecode).some(text => text.startsWith('Decode:')), false, 'no rate without decode time');

// Job answers (chat over /api/jobs) carry the same counts as conversation turns, including storage page faults.
const job = new El('div');
timingDetails(job, { timings: { prefillMs: 3700, decodeMs: 8000, completionTokens: 120, promptTokens: 485, majorFaults: 42, prefillMajorFaults: 30, decodeMajorFaults: 9 } });
assert.deepEqual(lines(job), [
  'Prompt processing: 3.7 s', 'Answer generation: 8.0 s', 'Generated tokens, answer and reasoning: 120',
  'Prompt tokens, all model turns: 485', 'Storage page faults in this answer: 42',
  'Storage page faults, prompt processing: 30', 'Storage page faults, answer generation: 9', 'Decode: 15.0 tok/s',
]);
// Answers from before the phase split keep the single total only.
const legacyFaults = new El('div');
timingDetails(legacyFaults, { timings: { prefillMs: 500, majorFaults: 7 } });
assert.deepEqual(lines(legacyFaults), ['Prompt processing: 0.5 s', 'Storage page faults in this answer: 7']);

const lan = new El('div');
setGlobal('location', { origin: 'https://192.0.2.20:8080' });
timingDetails(lan, { timings: { promptTokens: 10 } });
assert.equal(lan.children.length, 0, 'LAN browsers never show device timings');
console.log('Message timings checks passed: master lists every measured count with its label; LAN and legacy answers stay accurate');

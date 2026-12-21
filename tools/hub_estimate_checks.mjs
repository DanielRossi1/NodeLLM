// Regression (24 November, phone): a RAM estimate that cannot read the GGUF header says so, retries on demand, and the
// browser waits longer than the node's 30 s header budget. Hugging Face search results survive leaving the Models page.
import assert from 'node:assert/strict';
import { resetUserState } from '../web/api.js';
class Element {
  children = []; dataset = {}; attributes = {}; disabled = false; hidden = false; isConnected = true; tabIndex = 0;
  textContent = ''; className = ''; value = ''; onclick = null;
  constructor(tag) { this.tagName = tag; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; this.textContent = ''; }
  setAttribute(name, value) { this.attributes[name] = value; }
  removeAttribute(name) { delete this.attributes[name]; }
  querySelector(selector) {
    if (selector === '[data-fit-label]') return this.dataset.fitLabel !== undefined ? this : this.children.reduce((found, child) => found ?? child.querySelector?.(selector), null);
    return null;
  }
  contains() { return false; }
  scrollIntoView() {}
}
globalThis.document = { createElement: tag => new Element(tag), createTextNode: text => Object.assign(new Element('#text'), { textContent: String(text) }), activeElement: null };
const { append } = await import('../web/model-variants.js');
const { create: downloadView } = await import('../web/model-download.js');
const session = await import('../web/model-hub-session.js');
const MiB = 2 ** 20, GiB = 2 ** 30;
const file = { path: 'Qwen3.5-4B-Q4_K_M.gguf', bytes: Math.round(2.6 * GiB), sha256: 'a'.repeat(64), supported: true, reason: '' };
const library = { maximumModelBytes: 4 * GiB, defaultContextSize: 2048 };
const find = (node, predicate) => predicate(node) ? node : node.children.reduce((found, child) => found ?? find(child, predicate), null);
const note = node => find(node, item => item.className === 'muted small' && item.tagName === 'p');
const button = (node, pattern) => find(node, item => item.tagName === 'button' && pattern.test(item.textContent));
const settle = () => new Promise(resolve => setTimeout(resolve, 0));
const memory = { weightsBytes: 2.6 * GiB, kvBytes: 64 * MiB, estimatedBaseBytes: 3 * GiB, contextSize: 2048, ramAvailableBytes: 8 * GiB,
  budgetBytes: 8 * GiB, runtimeReserveBytes: 512 * MiB, estimatedRequiredBytes: 3.5 * GiB, fit: 'LIKELY_FITS', kvCache: 'F16' };
const timeout = 'Reading the GGUF header timed out after 30 seconds. Retry the RAM estimate; the download is not affected.';

// A header timeout is reported on the card with a Retry action; the second read succeeds and the label returns to Refresh.
const calls = [];
const root = new Element('div');
append(root, file, 'unsloth/Qwen3.5-4B-GGUF', 'rev', library, async (path, options) => {
  calls.push(path);
  if (calls.length === 1) throw new Error(timeout);
  return { descriptor: { architecture: 'qwen35', quantization: 'Q4_K_M', contextLength: 262144, declaredInputs: ['text'] }, memory, notLoadable: null };
}, () => true, async () => {}, task => task(), {});
await settle();
const card = root.children[0];
assert.match(note(card).textContent, /^Estimate unavailable: Reading the GGUF header timed out after 30 seconds\. Retry/);
const retry = button(card, /RAM fit$/);
assert.equal(retry.textContent, 'Retry RAM fit', 'a failed estimate offers Retry, not a silent Download');
assert.equal(retry.disabled, false);
retry.onclick();
await settle();
assert.equal(calls.length, 2, 'Retry reads the header again');
assert.equal(button(card, /RAM fit$/).textContent, 'Refresh RAM fit');
assert.equal(button(card, /^Download$/).disabled, false, 'the download is available once the estimate succeeds');

// The Automatic verdict (the preset a new model gets) is the primary label; the fixed-context table stays as the breakdown.
{
  const automaticRoot = new Element('div');
  const answer = automaticRoot_ => ({ descriptor: { architecture: 'qwen35', quantization: 'Q4_K_M', contextLength: 262144, declaredInputs: ['text'] }, memory,
    automatic: { fit: 'LIKELY_FITS', contextSize: 16384, maximumTokens: 8192, streamed: false, ramLimited: true } });
  append(automaticRoot, file, 'unsloth/Qwen3.5-4B-GGUF', 'rev', library, async () => answer(), () => true, async () => {}, task => task(), {});
  await settle();
  const automaticCard = automaticRoot.children[0];
  const label = find(automaticCard, item => item.dataset.fitLabel !== undefined);
  assert.equal(label.textContent, 'Automatic: Likely to fit in available RAM');
  assert.equal(automaticCard.dataset.fit, 'LIKELY_FITS');
  assert.match(find(automaticCard, item => item.tagName === 'p' && item.textContent.startsWith('Automatic preset')).textContent, /^Automatic preset: 16,384 tokens of context, up to 8,192 answer tokens \(limited by free RAM\)\. The table shows the estimate at 2,048 tokens\./);
  const tight = new Element('div');
  append(tight, file, 'o/r', 'rev', library, async () => ({ ...answer(), automatic: { fit: 'INSUFFICIENT', contextSize: 512, maximumTokens: 256, streamed: false, ramLimited: true } }), () => true, async () => {}, task => task(), {});
  await settle();
  assert.equal(find(tight.children[0], item => item.dataset.fitLabel !== undefined).textContent, 'Automatic: Not enough available RAM');
  assert.equal(tight.children[0].dataset.fit, 'INSUFFICIENT', 'an Automatic shortfall shades the card even if the fixed context fits');
}

// Search results and the opened repository are remembered for the browser session.
assert.equal(session.hubSession().repositories, null);
session.rememberSearch('qwen3.5', [{ id: 'unsloth/Qwen3.5-4B-GGUF' }]);
assert.deepEqual(session.hubSession(), { query: 'qwen3.5', repositories: [{ id: 'unsloth/Qwen3.5-4B-GGUF' }], repo: null, variants: null });
session.rememberVariants('unsloth/Qwen3.5-4B-GGUF', { files: [file] });
assert.equal(session.hubSession().repo, 'unsloth/Qwen3.5-4B-GGUF');
assert.equal(session.hubSession().repositories.length, 1, 'opening a repository keeps the search list');
resetUserState('sign-out');
assert.deepEqual(session.hubSession(), { query: '', repositories: null, repo: null, variants: null }, 'sign-out forgets the search and the opened repository');
session.rememberSearch('new', []);
assert.equal(session.hubSession().repositories.length, 0, 'a new search replaces the previous results');

// The browser waits for the estimate longer than the node's 30 s header budget, so the node's own message arrives first.
const api = await import('../web/api.js');
const delays = []; const realTimeout = globalThis.setTimeout, realClear = globalThis.clearTimeout, realFetch = globalThis.fetch;
globalThis.setTimeout = (fn, ms) => { delays.push(ms); return 0; };
globalThis.clearTimeout = () => {};
globalThis.fetch = () => new Promise(() => {});
try {
  api.request('/api/admin/models/estimate', { method: 'POST', body: '{}' }, '');
  api.request('/api/admin/models/variants', { method: 'POST', body: '{}' }, '');
} finally { globalThis.setTimeout = realTimeout; globalThis.clearTimeout = realClear; globalThis.fetch = realFetch; }
assert.deepEqual(delays, [45000, 45000], `estimate deadline ${delays}`);
// Download notices from the node (retry cause and attempt count, or a wait for the network) are shown while the transfer runs.
const progress = new Element('section');
const paint = downloadView(progress, async () => {});
paint({ state: 'DOWNLOADING', variant: { repository: 'unsloth/Qwen3.5-4B-GGUF', path: 'Qwen3.5-4B-Q4_K_M.gguf', bytes: 4 * GiB }, received: GiB, failedAttempts: 3,
  notice: 'Retrying (3/8): Connection timed out' });
assert.equal(find(progress, item => item.tagName === 'p' && item.className === 'small muted' && item.textContent.startsWith('Retrying')).textContent, 'Retrying (3/8): Connection timed out');
paint({ state: 'DOWNLOADING', variant: { repository: 'unsloth/Qwen3.5-4B-GGUF', path: 'Qwen3.5-4B-Q4_K_M.gguf', bytes: 4 * GiB }, received: GiB, failedAttempts: 0,
  notice: 'Waiting for a network connection.' });
assert.ok(find(progress, item => item.textContent === 'Waiting for a network connection.'), 'the network wait is visible');
console.log('Hub estimate checks passed: header timeout shows Retry and retries, search results and repository survive navigation, estimate deadline 45 s, download notices shown');

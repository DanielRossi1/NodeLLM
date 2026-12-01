// Regression (23 November, phone): a GGUF above the download limit says why and where to change it; RAM fit never blocks it.
import assert from 'node:assert/strict';
class Element {
  children = []; dataset = {}; attributes = {}; disabled = false; hidden = false; isConnected = true; tabIndex = 0;
  textContent = ''; className = ''; value = ''; onclick = null;
  constructor(tag) { this.tagName = tag; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; this.textContent = ''; }
  setAttribute(name, value) { this.attributes[name] = value; }
  querySelector() { return null; }
  contains() { return false; }
  scrollIntoView() {}
}
globalThis.document = { createElement: tag => new Element(tag), createTextNode: text => Object.assign(new Element('#text'), { textContent: String(text) }), activeElement: null };
const { append } = await import('../web/model-variants.js');
const MiB = 2 ** 20, GiB = 2 ** 30;
const file = { path: 'OLMoE-1B-7B-0924-Instruct-Q4_0.gguf', bytes: Math.round(3.67 * GiB), sha256: 'a'.repeat(64), supported: true, reason: '' };
const library = { maximumModelBytes: 2 * GiB, defaultContextSize: 2048 };
const card = (variant, limits = library) => {
  const root = new Element('div'), started = [];
  append(root, variant, 'bartowski/OLMoE', 'rev', limits, async () => { throw new Error('not called'); }, () => true,
    async body => { started.push(body); }, task => task(), {});
  return { root, started, cardNode: root.children[0] };
};
const find = (node, predicate) => predicate(node) ? node : node.children.reduce((found, child) => found ?? find(child, predicate), null);
const verdict = node => find(node, item => item.dataset.fitLabel === '');
const note = node => find(node, item => item.className === 'muted small' && item.tagName === 'p');
const download = node => find(node, item => item.textContent === 'Download' && item.tagName === 'button');

const oversize = card(file);
assert.equal(verdict(oversize.cardNode).textContent, 'Above the download limit');
assert.match(note(oversize.cardNode).textContent, /3\.67 GiB is above the download limit of 2\.00 GiB per model/);
assert.match(note(oversize.cardNode).textContent, /Raise "Download limit per model" in Administration/);
assert.equal(download(oversize.cardNode).disabled, true, 'an oversize file is not downloaded silently');

const raised = card(file, { ...library, maximumModelBytes: 4 * GiB });
assert.notEqual(verdict(raised.cardNode).textContent, 'Above the download limit', 'an explicit higher limit allows the variant');

const unsupported = card({ ...file, supported: false, reason: 'A single GGUF file with a published SHA-256 checksum is required' });
assert.equal(verdict(unsupported.cardNode).textContent, 'Unavailable variant');
assert.match(note(unsupported.cardNode).textContent, /published SHA-256 checksum/);

// A refused start is shown on the card instead of disappearing.
const refused = { ...file, bytes: 1 * MiB };
const failing = new Element('div');
append(failing, refused, 'owner/repo', 'rev', library, async () => { throw new Error('unused'); }, () => true,
  async () => { throw new Error('The model exceeds the configured download limit'); }, task => task(), {});
const button = download(failing.children[0]);
button.disabled = false;
await button.onclick();
assert.match(note(failing.children[0]).textContent, /Download not started: The model exceeds the configured download limit/);
console.log('Model variant limit checks passed: oversize variants explain the limit, refusals stay visible on the card');

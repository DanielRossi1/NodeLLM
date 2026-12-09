// Projector (mmproj) in the Models page: a projector file is a companion download read from its header, never from its name;
// the Vision section shows association states and lets the master associate only through explicit buttons.
import assert from 'node:assert/strict';
class Element {
  children = []; dataset = {}; attributes = {}; disabled = false; hidden = false; isConnected = true; tabIndex = 0; open = false;
  textContent = ''; className = ''; value = ''; onclick = null; listeners = {};
  constructor(tag) { this.tagName = tag; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; this.textContent = ''; }
  setAttribute(name, value) { this.attributes[name] = value; }
  removeAttribute(name) { delete this.attributes[name]; }
  addEventListener(name, listener) { this.listeners[name] = listener; }
  querySelector() { return null; }
  contains() { return false; }
  scrollIntoView() {}
}
globalThis.document = { createElement: tag => new Element(tag), createTextNode: text => Object.assign(new Element('#text'), { textContent: String(text) }), activeElement: null };
globalThis.window = { confirm: () => true };
const { append } = await import('../web/model-variants.js');
const vision = await import('../web/model-vision.js');
const fit = await import('../web/model-fit.js');
const memoryView = await import('../web/model-memory.js');
const MiB = 2 ** 20;
const find = (node, predicate) => predicate(node) ? node : node.children.reduce((found, child) => found ?? find(child, predicate), null);
const all = (node, predicate, out = []) => { if (predicate(node)) out.push(node); node.children.forEach(child => all(child, predicate, out)); return out; };
const button = (node, pattern) => find(node, item => item.tagName === 'button' && pattern.test(item.textContent));
const text = node => [node.textContent, ...node.children.map(text)].join(' ');
const settle = () => new Promise(resolve => setTimeout(resolve, 0));

// 1. A projector card: the header decides. Download is enabled, the label says companion, no RAM verdict is invented.
const projectorFile = { path: 'mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf', bytes: 424 * MiB, sha256: 'b'.repeat(64), supported: true, reason: '' };
const projector = { projectorBytes: 424 * MiB, encoderMarginBytes: 270 * MiB, extraBytes: 694 * MiB, imageTokenCap: 256, projectionDim: 2048, projectorType: 'qwen3vl_merger' };
const started = [];
const root = new Element('div');
append(root, projectorFile, 'Qwen/Qwen3-VL-2B-Instruct-GGUF', 'r'.repeat(40), { maximumModelBytes: 4 * 2 ** 30, defaultContextSize: 2048 },
  async () => ({ descriptor: { architecture: 'clip', quantization: 'Q8_0', declaredInputs: ['images'] }, memory: {}, notLoadable: 'This file is a vision projector (mmproj)...', projector }),
  () => true, async body => { started.push(body); }, task => task(), {});
await settle();
const card = root.children[0];
assert.equal(button(card, /^Download projector$/)?.disabled, false, 'a projector is a companion download');
assert.match(text(card), /Adds about 694 MiB of RAM when attached/);
assert.match(text(card), /associate it with a compatible model/);
await button(card, /^Download projector$/).onclick(); await settle();
assert.deepEqual(started, [{ repository: 'Qwen/Qwen3-VL-2B-Instruct-GGUF', revision: 'r'.repeat(40), path: projectorFile.path }]);

// 2. A file that merely LOOKS like a projector but is a language model by header stays a normal download.
const lookalike = new Element('div');
append(lookalike, { ...projectorFile, path: 'mmproj-lookalike.gguf' }, 'a/b', 'r'.repeat(40), { maximumModelBytes: 4 * 2 ** 30, defaultContextSize: 2048 },
  async () => ({ descriptor: { architecture: 'qwen3', quantization: 'Q4_K_M', declaredInputs: ['text'] }, notLoadable: null, memory: { fit: 'LIKELY_FITS', contextSize: 2048 } }), () => true, async () => {}, task => task(), {});
await settle();
assert.equal(button(lookalike.children[0], /^Download$/)?.disabled, false);
assert.equal(button(lookalike.children[0], /^Download projector$/), null);

// 3. Fit label for a companion.
const labelled = new Element('section'); const label = new Element('p'); label.dataset.fitLabel = ''; labelled.append(label);
labelled.querySelector = selector => selector === '[data-fit-label]' ? label : null;
fit.apply(labelled, null, { companion: true });
assert.equal(label.textContent, 'Vision projector'); assert.equal(labelled.dataset.fit, 'COMPANION');

// 4. Vision section states, association by explicit button only, incompatible candidates refused with the node's reason.
const sent = [];
const helpers = { action: (label, callback) => { const item = new Element('button'); item.textContent = label; item.onclick = callback; return item; },
  send: async (...args) => { sent.push(args); }, working: false, client: async () => ({ repository: 'q/r', revision: 'v'.repeat(40), files: [{ path: 'mmproj-q8.gguf', bytes: 424 * MiB }] }), active: () => true };
const model = { id: 'm1', displayName: 'Qwen3-VL', repository: 'q/r', revision: 'v'.repeat(40) };
const base = { models: [model], download: { state: 'IDLE' } };
const candidates = [{ id: 'p1', name: 'mmproj-q8.gguf', bytes: 424 * MiB, reason: null }, { id: 'p2', name: 'mmproj-wide.gguf', bytes: 1 * MiB, reason: 'The projector outputs 4096 values per image token but this model\'s embeddings are 2048 wide.' }];
let section = vision.section(model, { ...base, vision: { m1: { state: 'NONE', candidates } } }, helpers);
assert.match(text(section), /No projector associated/);
assert.match(text(section), /Cannot be used: The projector outputs 4096/);
const use = all(section, item => item.tagName === 'button' && /Use this projector/.test(item.textContent));
assert.equal(use.length, 1, 'only the compatible projector can be chosen');
await use[0].onclick();
assert.deepEqual(sent.pop(), ['/api/admin/models/m1/projector', { projectorId: 'p1' }, 'PUT']);
section = vision.section(model, { ...base, download: { state: 'DOWNLOADING', variant: { repository: 'q/r' } }, vision: { m1: { state: 'NONE', candidates: [] } } }, helpers);
assert.equal(section.dataset.vision, 'DOWNLOADING');
const linked = { state: 'ASSOCIATED', candidates, projector: { id: 'p1', name: 'mmproj-q8.gguf', bytes: 424 * MiB, sha256: 'b'.repeat(64), repository: 'q/r', revision: 'v'.repeat(40), extraBytes: 694 * MiB } };
section = vision.section(model, { ...base, vision: { m1: linked } }, helpers);
assert.match(text(section), /SHA-256 b{64}/); assert.match(text(section), /Adds about 694 MiB/);
await button(section, /^Remove association$/).onclick();
assert.deepEqual(sent.pop(), ['/api/admin/models/m1/projector', {}, 'DELETE']);
const attached = { ...linked, state: 'ATTACHED', loaded: { attached: true, attachMs: 600, selfTest: { passed: true, ms: 9000, imageTokens: 4, answer: 'Red and blue' } } };
section = vision.section(model, { ...base, vision: { m1: attached } }, helpers);
assert.equal(section.dataset.vision, 'ATTACHED'); assert.match(text(section), /Self-test at load: passed in 9\.0 s/);
const unavailable = { ...linked, state: 'UNAVAILABLE', reason: 'The free RAM could not hold the projector and its encoder (about 694 MiB) with this model, so it loaded text-only.' };
section = vision.section(model, { ...base, vision: { m1: unavailable } }, helpers);
assert.equal(section.dataset.vision, 'UNAVAILABLE'); assert.match(text(section), /loaded text-only/);
// Offers: projector files of the model's own repository, fetched when the section opens; the download is tied to this model.
section = vision.section(model, { ...base, vision: { m1: { state: 'NONE', candidates: [] } } }, helpers);
section.open = true; await section.listeners.toggle(); await settle();
await button(section, /^Download projector$/).onclick();
assert.deepEqual(sent.pop(), ['/api/admin/models/m1/projector-download', { repository: 'q/r', revision: 'v'.repeat(40), path: 'mmproj-q8.gguf' }]);

// 5. Projector row: never loadable, deletion blocked while attached.
const row = vision.projectorRow({ id: 'p1', displayName: 'mmproj-q8.gguf', bytes: 424 * MiB, sha256: 'b'.repeat(64), descriptor: { projectorType: 'qwen3vl_merger', projectionDim: 2048 } },
  { ...base, vision: { m1: attached } }, helpers);
assert.equal(button(row, /^Load/), null); assert.equal(button(row, /^Delete projector$/).disabled, true); assert.match(text(row), /Used by: Qwen3-VL/);

// 6. Memory view includes the projector and states that it is an estimate.
const memory = new Element('div');
memoryView.render(memory, { contextSize: 2048, weightsBytes: 1000 * MiB, kvBytes: 100 * MiB, ramAvailableBytes: 3000 * MiB, estimatedRequiredBytes: 1500 * MiB, fit: 'LIKELY_FITS', budgetBytes: 2500 * MiB,
  vision: { fit: 'INSUFFICIENT', extraBytes: 694 * MiB, projectorBytes: 424 * MiB, encoderMarginBytes: 270 * MiB, requiredWithProjectorBytes: 2194 * MiB, budgetBytes: 1900 * MiB, formula: 'projector file + 110 MiB + 0.625 MiB per image token (cap)' } });
assert.match(text(memory), /Vision projector adds about 694 MiB.*does not fit, the model would load text-only.*Estimate: projector file/);
console.log('Projector page checks passed: companion download by header, Vision states, explicit association, estimate text');

import assert from 'node:assert/strict';

// Permissive stand-in: every element accepts the members mcp-ui.js touches; fields are looked up by selector.
class Node {
  constructor(tag = 'div') { this.tag = tag; this.children = []; this.textContent = ''; this.value = ''; this.disabled = false; this.checked = false; this.hidden = false; this.attrs = {}; }
  append(...nodes) { this.children.push(...nodes); } replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attrs[name] = value; } addEventListener() {} reset() {} focus() {}
}
const nodes = new Map(), field = selector => { if (!nodes.has(selector)) nodes.set(selector, new Node()); return nodes.get(selector); };
const root = { querySelector: field, querySelectorAll: () => [] };
const form = new Node('form'); nodes.set('[data-mcp-add]', form);
const listeners = new Map();
globalThis.document = { createElement: tag => new Node(tag), querySelector: selector => selector === '#mcp-servers' ? root : null };
globalThis.window = { addEventListener: (name, fn) => listeners.set(name, fn), removeEventListener: name => listeners.delete(name) };
const { bind } = await import('../web/mcp-ui.js');
const tick = () => new Promise(resolve => setImmediate(resolve));

let releaseList = null, loads = 0; const posts = [];
const client = async (path, options) => {
  if (options?.method === 'POST') { posts.push(JSON.parse(options.body)); await new Promise(resolve => { releaseList = resolve; }); throw new Error('Refused'); } // the write fails, so only a queued reload can add a load
  loads++; return { servers: [] };
};
const unbind = bind(client); await tick();
assert.equal(loads, 1, 'the initial load ran');

// Regression: an update arriving while a write is running is not dropped; one reload runs when the write finishes.
field('#mcp-name').value = 'docs'; field('#mcp-url').value = 'https://example.org/mcp'; field('#mcp-token').value = 'secret-token';
form.onsubmit({ preventDefault() {} }); await tick();
assert.equal(posts.length, 1); assert.equal(field('#mcp-token').value, '', 'the token is cleared once the request starts');
listeners.get('nodellm:updated')(); listeners.get('nodellm:updated')(); await tick();
assert.equal(loads, 1, 'no reload while the write is running');
releaseList(); await tick(); await tick(); await tick();
assert.equal(loads, 2, 'the updates that arrived while busy reload once after the write');
const afterWrite = loads;

// Regression: a submit while busy keeps the typed token (the request never starts).
field('#mcp-token').value = 'second-secret';
form.onsubmit({ preventDefault() {} }); await tick(); releaseList?.(); await tick();
const second = posts.length;
// Submit again while the first one is still pending to prove the busy path.
let busyRelease; const slow = bind(async (path, options) => { if (options?.method === 'POST') await new Promise(resolve => { busyRelease = resolve; }); return { servers: [] }; });
unbind();
await tick();
field('#mcp-token').value = 'third'; form.onsubmit({ preventDefault() {} }); await tick();
field('#mcp-token').value = 'typed-while-busy'; form.onsubmit({ preventDefault() {} }); await tick();
assert.equal(field('#mcp-token').value, 'typed-while-busy', 'a submit refused as busy must not wipe the token field');
busyRelease(); await tick(); slow();
assert.ok(second >= 1 && afterWrite === 2);
console.log('MCP run queue checks passed: update queued while busy, token kept while busy');

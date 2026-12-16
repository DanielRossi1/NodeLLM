// Models page wiring: a failed download action is shown on the download card, and an older library reply never replaces a newer one.
import assert from 'node:assert/strict';
const ORIGIN = 'https://nodellm.local';
// The native channel is a fake port: the page is master only when its origin is the app's, and the handshake hands over the port.
globalThis.location = { origin: ORIGIN };
globalThis.window = globalThis;
const listeners = new Map();
globalThis.addEventListener = (type, handler) => { listeners.set(type, [...(listeners.get(type) ?? []), handler]); };
globalThis.removeEventListener = () => {};
globalThis.dispatchEvent = event => { for (const handler of listeners.get(event.type) ?? []) handler(event); return true; };
const replies = new Map(), deferred = new Map(), sent = [];
const port = {
  onmessage: null,
  postMessage(text) {
    const message = JSON.parse(text); sent.push(message);
    const reply = replies.get(message.path);
    const answer = typeof reply === 'function' ? reply(message) : reply;
    if (answer && typeof answer.then === 'function') answer.then(value => port.onmessage({ data: JSON.stringify({ id: message.id, ...value }) }));
    else setImmediate(() => port.onmessage({ data: JSON.stringify({ id: message.id, ...(answer ?? { status: 404, body: '{"code":"NOT_FOUND","message":"no route"}' }) }) }));
  },
};

// Minimal DOM: every element id resolves to one stable element; the members the page uses are real.
class Stub {
  constructor(tag = 'div') { this.tagName = tag; this.children = []; this.attributes = {}; this.dataset = {}; this.textContent = ''; this.hidden = false; this.disabled = false; this.className = ''; this.isConnected = true; this.value = ''; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attributes[name] = String(value); }
  getAttribute(name) { return this.attributes[name] ?? null; }
  removeAttribute(name) { delete this.attributes[name]; delete this[name]; }
  contains(node) { return node === this || this.children.some(child => child.contains?.(node)); }
  addEventListener() {} removeEventListener() {} focus() {} scrollIntoView() {} click() {}
}
const fields = new Map();
const field = id => { if (!fields.has(id)) fields.set(id, new Stub()); return fields.get(id); };
globalThis.document = {
  activeElement: null, hidden: false,
  querySelector: selector => (selector.startsWith('#') ? field(selector.slice(1)) : null),
  querySelectorAll: () => [], createElement: tag => new Stub(tag), addEventListener() {}, removeEventListener() {},
};

const { connect, disconnect } = await import('../web/api.js');
const native = await import('../web/native.js');
// The native module attached its handshake listener when it loaded; the app's page load hands it the port.
for (const handler of listeners.get('message') ?? []) handler({ data: 'nodellm:port', ports: [port], source: null });
const { bind } = await import('../web/models-page.js');

const settle = async () => { for (let turn = 0; turn < 30; turn++) await new Promise(resolve => setImmediate(resolve)); };
const json = (status, value) => ({ status, body: JSON.stringify(value) });
const variant = { repository: 'owner/repo', path: 'model.gguf', bytes: 1000 };
const library = (download) => ({ models: [], active: null, download, memory: {}, notLoadable: {}, vision: {}, task: null,
  orphans: { files: [], bytes: 0 }, defaultContextSize: 4096, maximumModelBytes: 4 * 2 ** 30, storageFreeBytes: 2 ** 30 });
const downloading = { state: 'DOWNLOADING', variant, received: 250, fileName: 'model-1.gguf' };
replies.set('/api/capabilities', json(200, { models: [], imageModel: null }));
replies.set('/api/admin/node', json(200, {}));
replies.set('/api/session', json(200, {}));

await connect('fixture');
replies.set('/api/admin/models', json(200, library(downloading)));
replies.set('/api/admin/models/download/pause', json(409, { code: 'DOWNLOAD_NOT_RUNNING', message: 'The download is no longer running.' }));
const close = bind();
await settle();
const card = field('model-download');
assert.equal(card.hidden, false, 'the download card is shown for a running download');
const [, , , , , error, actions] = card.children;
const pause = actions.children[0];

// Regression: a failed Pause used to be written only to the page-wide status line; the card itself never said the action failed.
await pause.onclick();
assert.equal(error.textContent, 'The download is no longer running.', 'a failed download action is shown on the download card');

// Regression: a library reply that was requested before a newer one must not overwrite the newer state.
const paused = library({ ...downloading, state: 'PAUSED', received: 400, notice: 'Your partial file is kept.' });
const older = library(downloading);
let requestCount = 0;
replies.set('/api/admin/models', () => {
  requestCount++;
  return new Promise(resolve => deferred.set(requestCount, resolve));
});
// Two refreshes overlap: the first request sent is the older one, and it is answered last.
globalThis.dispatchEvent({ type: 'nodellm:updated' });
await settle();
globalThis.dispatchEvent({ type: 'nodellm:updated' });
await settle();
const olderRequest = deferred.get(1), newerRequest = deferred.get(2);
assert.ok(olderRequest && newerRequest, 'two library requests are in flight');
newerRequest(json(200, paused));
await settle();
olderRequest(json(200, older));
await settle();
assert.equal(card.children[0].textContent, 'Download paused', 'an older library reply does not replace a newer download state');

close();
disconnect();
console.log('Models page download checks passed: failed download actions show on the card, older library replies never overwrite newer state');

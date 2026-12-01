// Editor inside the file viewer: Tab, Enter, Ctrl+S, find bar, undo buttons and version history with a 404 fallback.
import assert from 'node:assert/strict';
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.dataset = {}; this.attrs = {}; this.listeners = {}; this.value = ''; this.ownText = ''; this.hidden = false; this.parent = null; this.style = {}; this.selectionStart = 0; this.selectionEnd = 0; }
  set textContent(value) { this.ownText = String(value); this.children = []; } get textContent() { return this.ownText + this.children.map(child => child.textContent).join(''); }
  set id(value) { this.attrs.id = value; } get id() { return this.attrs.id; }
  set className(value) { this.attrs.class = String(value); } get className() { return this.attrs.class || ''; }
  append(...nodes) { for (const node of nodes) { const child = typeof node === 'string' ? Object.assign(new Node('#text'), { ownText: node }) : node; child.parent = this; this.children.push(child); } }
  replaceChildren(...nodes) { this.children = []; this.append(...nodes); }
  remove() { if (this.parent) this.parent.children = this.parent.children.filter(child => child !== this); }
  setAttribute(key, value) { this.attrs[key] = String(value); } getAttribute(key) { return this.attrs[key]; }
  addEventListener(type, fn) { this.listeners[type] = fn; } focus() { document.activeElement = this; }
  setSelectionRange(start, end) { this.selectionStart = start; this.selectionEnd = end; }
  setRangeText(text, from, to) { this.value = this.value.slice(0, from) + text + this.value.slice(to); this.selectionStart = this.selectionEnd = from + text.length; }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
  querySelectorAll(selector) { return this.all().filter(node => (selector.startsWith('#') ? node.id === selector.slice(1) : selector.startsWith('.') ? node.className.split(' ').includes(selector.slice(1)) : node.tag === selector)); }
}
const body = new Node('body');
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => Object.assign(new Node('#text'), { ownText: String(text) }), body, activeElement: null, querySelector: selector => body.querySelector(selector) };
globalThis.window = { confirm: () => true, addEventListener() {}, removeEventListener() {} };
const viewer = await import('../web/file-viewer.js');
const view = () => body.querySelector('#file-viewer');
const button = label => view().all().find(node => node.tag === 'button' && node.textContent === label);
const key = (node, event) => node.listeners.keydown({ key: '', ctrlKey: false, metaKey: false, altKey: false, shiftKey: false, preventDefault() {}, ...event });

const files = new Map([['app.py', { content: 'def f():\n  return 1', version: 1 }]]), writes = [];
const client = async (url, { body: text } = {}) => {
  const data = JSON.parse(text || '{}');
  if (url.endsWith('/files/read')) return { path: data.path, ...files.get(data.path) };
  if (url.endsWith('/files/write')) { writes.push(data); files.set(data.path, { content: data.content, version: data.expectedVersion + 1 }); return { version: data.expectedVersion + 1 }; }
  if (url.includes('/history?')) { if (globalThis.historyMissing) throw Object.assign(Error('Project operation unavailable'), { status: 404 }); return { versions: [{ version: 1, at: '2026-11-20T10:00:00Z', bytes: 16, author: 'user' }] }; }
  if (url.includes('/version?')) return { content: 'def old():\n  pass' };
  throw Error(url);
};
const project = { id: 'p', files: [{ path: 'app.py', version: 1, bytes: 17 }] };
const options = { notify() {}, ask: async () => {}, changed() {} };

await viewer.open(project, 'app.py', client, options);
button('Edit').onclick();
const area = view().querySelector('#work-code');
assert.equal(area.attrs['aria-label'], 'File content');
assert.ok(view().querySelector('.tok-keyword') && view().querySelector('.file-editor-tools'), 'keywords highlighted, tools shown');

// Tab inserts two spaces at the caret; Shift+Tab removes them again.
area.setSelectionRange(0, 0); key(area, { key: 'Tab', preventDefault() {} });
assert.equal(area.value.slice(0, 4), '  de', 'Tab inserts spaces at the caret');
assert.equal(viewer.dirty(), true, 'typing marks the draft as changed');
assert.ok(view().textContent.includes('Unsaved changes'), 'the status reports unsaved changes');
key(area, { key: 'Tab', shiftKey: true, preventDefault() {} });
assert.equal(area.value.startsWith('def f'), true, 'Shift+Tab removes the indentation');

// Enter keeps the indentation of the line and opens a level after a colon.
area.setSelectionRange(8, 8); key(area, { key: 'Enter', preventDefault() {} });
assert.equal(area.value, 'def f():\n  \n  return 1', 'Enter after a colon opens one more level, keeping the line indentation');

// Find: the count follows the query; Enter steps to the next match and wraps.
key(area, { key: 'f', ctrlKey: true, preventDefault() {} });
const finder = view().querySelector('.find-bar'), findInput = view().querySelector('.find-input');
assert.equal(finder.hidden, false, 'Ctrl+F opens the find bar');
findInput.value = 'return'; findInput.oninput();
assert.equal(view().querySelector('.find-count').textContent, '1 match');
finder.onsubmit({ preventDefault() {} });
assert.equal(view().querySelector('.find-count').textContent, '1 of 1', 'Enter steps to the match');
assert.equal(area.selectionStart, area.value.indexOf('return'), 'the match is selected in the editor');

// Ctrl+S saves the draft with the version the viewer read.
key(area, { key: 's', ctrlKey: true, preventDefault() {} });
await new Promise(done => setTimeout(done, 0));
assert.equal(writes.length, 1, 'Ctrl+S saves');
assert.equal(writes[0].expectedVersion, 1);
assert.equal(view().querySelector('.file-viewer-source') !== null, true, 'a saved file returns to reading mode');
viewer.clear();

// Version history opens from the menu; older nodes without the route show a clear message.
await viewer.open(project, 'app.py', client, options);
const menu = view().querySelector('.file-viewer-menu');
menu.all().find(node => node.textContent === 'Version history').onclick();
await new Promise(done => setTimeout(done, 0));
assert.ok(view().textContent.includes('Version history') && view().textContent.includes('Version 1'), 'versions are listed');
viewer.clear();
globalThis.historyMissing = true;
await viewer.open(project, 'app.py', client, options);
view().querySelector('.file-viewer-menu').all().find(node => node.textContent === 'Version history').onclick();
await new Promise(done => setTimeout(done, 0));
assert.ok(view().textContent.includes('not available on this node yet'), 'a 404 is reported as unavailable');
viewer.clear();
console.log('File editor checks passed: Tab and Enter editing, Ctrl+S save, find count, version list and unavailable history');

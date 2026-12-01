import assert from 'node:assert/strict';
import { create } from '../web/model-download.js';
class Element {
  children = []; attributes = {}; hidden = false; textContent = '';
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attributes[name] = value; }
  removeAttribute(name) { delete this[name]; delete this.attributes[name]; }
  constructor(tag) { this.tagName = tag; }
}
globalThis.document = { createElement: tag => new Element(tag) };
const root = new Element('section'), calls = []; let release, active = true;
const render = create(root, async path => { calls.push(path); await new Promise(resolve => { release = resolve; }); }, () => active);
const [title, file, progress, amount, status, error, actions] = root.children;
const [pause, resume, cancel] = actions.children;
const variant = { repository: 'owner/repo', path: '<b>model.gguf</b>', bytes: 1000 };
render({ state: 'IDLE' }); assert(root.hidden); assert.equal(calls.length, 0);
render({ state: 'DOWNLOADING', variant, received: 250 });
assert(!root.hidden); assert.equal(title.textContent, 'Downloading model'); assert(file.textContent.includes('<b>model.gguf</b>'));
assert.equal(progress.value, 250); assert.equal(progress.max, 1000); assert.match(amount.textContent, /^25%/);
assert.equal(progress.attributes['aria-valuetext'], '25% downloaded'); assert(!pause.hidden && resume.hidden && !cancel.hidden);
const waiting = pause.onclick(); await pause.onclick(); assert.deepEqual(calls, ['/api/admin/models/download/pause']);
assert(actions.children.every(button => button.disabled));
render({ state: 'PAUSING', variant, received: 400 }); assert.equal(root.children[2], progress, 'Polling preserves the live progress element');
release(); await waiting;
render({ state: 'PAUSED', variant, received: 400 }); assert(!resume.hidden && pause.hidden); assert.match(status.textContent, /partial file is kept/);
render({ state: 'PAUSED', variant, received: 400, notice: 'Paused: no network. It resumes when the connection is back.' });
assert.equal(status.textContent, 'Paused: no network. It resumes when the connection is back.', 'A paused download shows the backend notice');
render({ state: 'PAUSED', variant, received: 400, notice: 'Paused: no network. Tap Resume when the connection is back.' });
assert.equal(status.textContent, 'Paused: no network. Tap Resume when the connection is back.', 'Without auto-resume the notice asks for Resume');
render({ state: 'VERIFYING', variant, received: 1000 }); assert(!Object.hasOwn(progress, 'value')); assert.match(status.textContent, /Checking SHA-256/);
assert(!title.textContent.includes('verified')); assert.match(amount.textContent, /^100%/);
render({ state: 'FAILED', variant, received: 600, error: 'Checksum mismatch' }); assert.equal(error.textContent, 'Checksum mismatch'); assert(!resume.hidden && !cancel.hidden);
render({ state: 'COMPLETED', variant, received: 1000 }); assert.equal(title.textContent, 'Download verified'); assert.match(status.textContent, /Loading is a separate action/);
assert(actions.children.every(button => button.hidden));
render({ state: 'DOWNLOADING', received: 10 }); assert(!Object.hasOwn(progress, 'value')); assert.match(amount.textContent, /downloaded/);
active = false; await cancel.onclick(); assert.equal(calls.length, 1, 'Unmount cannot start an operation');
console.log('Download UI checks passed: byte progress/percent, unknown and verification states, partial resume, explicit one-shot controls, stable DOM and no auto download/load');

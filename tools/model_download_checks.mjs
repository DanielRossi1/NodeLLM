import assert from 'node:assert/strict';
import { create, blocksNewDownload } from '../web/model-download.js';
class Element {
  children = []; attributes = {}; hidden = false; textContent = '';
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attributes[name] = value; }
  removeAttribute(name) { delete this[name]; delete this.attributes[name]; }
  constructor(tag) { this.tagName = tag; }
}
globalThis.document = { createElement: tag => new Element(tag) };
const root = new Element('section'), calls = []; let release, active = true, libraryModels = [];
const render = create(root, async path => { calls.push(path); await new Promise(resolve => { release = resolve; }); }, () => active, () => libraryModels);
const [title, file, progress, amount, status, error, actions] = root.children;
const [pause, resume, cancel, dismiss] = actions.children;
const variant = { repository: 'owner/repo', path: '<b>model.gguf</b>', bytes: 1000 };
// Regression: the backend refuses a new download while one is FAILED, but the file list still offered Download.
for (const state of ['DOWNLOADING', 'VERIFYING', 'PAUSING', 'PAUSED', 'CANCELLING', 'FAILED']) assert(blocksNewDownload(state), state);
for (const state of ['IDLE', 'COMPLETED', undefined]) assert(!blocksNewDownload(state), String(state));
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
assert.match(status.textContent, /Resume continues from the partial file; Cancel discards it/, 'A failed download explains Resume and Cancel');
assert.equal(title.textContent, 'Download failed');
// Regression: a discarded (unreadable) partial file reports resumable=false: no Resume, the error shown, only Cancel.
render({ state: 'FAILED', variant, received: 600, resumable: false, error: 'The downloaded file was discarded' });
assert(resume.hidden && !cancel.hidden && pause.hidden, 'a non-resumable failure offers only Cancel');
assert.equal(error.textContent, 'The downloaded file was discarded'); assert.match(status.textContent, /Cancel this download/);
render({ state: 'COMPLETED', variant, received: 1000 }); assert.equal(title.textContent, 'Download verified'); assert.match(status.textContent, /Loading is a separate action/);
assert(pause.hidden && resume.hidden && cancel.hidden && !dismiss.hidden, 'A verified download offers only Dismiss');
// Regression: a verified download stayed under the search box after the model was in the library. It collapses into the library row,
// a transient verified card can be dismissed, and a new search clears it.
const verified = { ...variant, sha256: 'c'.repeat(64) };
libraryModels = [{ sha256: verified.sha256, bytes: verified.bytes }];
render({ state: 'COMPLETED', variant: verified, fileName: 'model-1.gguf', received: 1000 });
assert(root.hidden, 'A verified model already listed in the library leaves no card');
libraryModels = [];
render({ state: 'COMPLETED', variant: verified, fileName: 'model-1.gguf', received: 1000 });
assert(!root.hidden, 'A verified model not yet in the library keeps its card');
dismiss.onclick(); assert(root.hidden, 'Dismiss hides the verified card');
render({ state: 'COMPLETED', variant: verified, fileName: 'model-1.gguf', received: 1000 });
assert(root.hidden, 'A dismissed card stays hidden across polls');
render({ state: 'DOWNLOADING', variant, fileName: 'model-2.gguf', received: 10 });
assert(!root.hidden, 'A new download shows its card again');
render({ state: 'COMPLETED', variant: verified, fileName: 'model-2.gguf', received: 1000 });
assert(!root.hidden); render.dismissCompleted();
assert(root.hidden, 'A new search clears the verified card');
render({ state: 'DOWNLOADING', received: 10 }); assert(!Object.hasOwn(progress, 'value')); assert.match(amount.textContent, /downloaded/);
active = false; await cancel.onclick(); assert.equal(calls.length, 1, 'Unmount cannot start an operation');
// A later download of the same file name is not hidden by an earlier dismissal, a stale action failure is cleared by the next record,
// and the error paragraph is announced.
active = true;
assert.equal(error.attributes.role, 'alert', 'the error paragraph is an alert');
render({ state: 'COMPLETED', variant: verified, fileName: 'model-3.gguf', received: 1000 });
dismiss.onclick(); assert(root.hidden, 'the completed card is dismissed');
render({ state: 'DOWNLOADING', variant, fileName: 'model-3.gguf', received: 10 });
render({ state: 'COMPLETED', variant: verified, fileName: 'model-3.gguf', received: 1000 });
assert(!root.hidden, 'a later download of the same file shows its card again');
const failRoot = new Element('section');
const failing = create(failRoot, async () => { throw new Error('Resume refused'); }, () => true, () => []);
const [, , , , , failError, failActions] = failRoot.children;
failing({ state: 'PAUSED', variant, fileName: 'model-4.gguf', received: 400 });
await failActions.children[1].onclick();
assert.equal(failError.textContent, 'Resume refused', 'a failed action is shown');
failing({ state: 'PAUSED', variant, fileName: 'model-4.gguf', received: 400 });
assert.equal(failError.textContent, '', 'a new record clears the stale action failure');
// A projector download's association outcome is its notice: the card keeps it visible until Dismiss, even when the library lists the file.
libraryModels = [{ sha256: verified.sha256, bytes: verified.bytes }];
render({ state: 'COMPLETED', variant: verified, fileName: 'model-5.gguf', received: 1000, notice: 'Projector downloaded but not associated: no model' });
assert(!root.hidden, 'a completed download with an outcome notice keeps its card until dismissed');
assert.match(status.textContent, /Projector downloaded but not associated: no model$/, 'the association outcome is shown after the verified line');
dismiss.onclick(); assert(root.hidden, 'Dismiss hides the card with the outcome');
libraryModels = [];
console.log('Download UI checks passed: byte progress/percent, unknown and verification states, partial resume, explicit one-shot controls, stable DOM and no auto download/load');

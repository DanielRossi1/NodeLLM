// Image attachments: capability gating (gallery, camera), draft and message rendering, history for a text-only model.
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {readFile, readdir} from 'node:fs/promises';
const WEB = new URL('../web/', import.meta.url).pathname, calls = [];
// Dialog mock: like a browser, close() on an open dialog fires a 'close' event to its listeners.
const el = (tag = 'div') => ({tag, children: [], attrs: {}, hidden: false, disabled: false, className: '', textContent: '', files: [], value: '', src: '', alt: '', open: false, listeners: {}, title: '',
  classList: {add() {}}, setAttribute(k, v) { this.attrs[k] = v; }, getAttribute(k) { return this.attrs[k] ?? null; }, removeAttribute(k) { delete this.attrs[k]; }, focus() { this.focused = true; }, append(...items) { this.children.push(...items); }, replaceChildren() { this.children = []; },
  addEventListener(type, listener) { (this.listeners[type] ||= []).push(listener); },
  remove() { this.removed = true; }, click() { this.clicked = true; }, showModal() { this.open = true; },
  close() { if (!this.open) return; this.open = false; for (const listener of this.listeners.close || []) listener({type: 'close'}); this.onclose?.({type: 'close'}); }});
const blobUrls = {created: [], revoked: []}, delivered = [], held = [], heldFor = name => held.find(entry => entry.path.includes(`/${name}/`));
const bodyEl = el('body');
const controls = Object.fromEntries(['#attach-file', '#attachment-file', '#attach-image', '#attachment-image', '#take-photo', '#attachment-camera', '#attachment-image-note', '#attachment-note', '#attachment-draft', '#attach-sheet', '#attach-sheet-document', '#attach-sheet-close'].map(key => [key, el()]));
const state = {coarse: false, native: false, camera: false, caps: {imageInput: false, documentInput: true}, missing: false, hold: false};
const client = async (path, options = {}) => {
  calls.push(`${options.method || 'GET'} ${path}`);
  if (path === '/api/capabilities') return state.caps;
  if (path.endsWith('/image')) {
    if (state.missing) throw Error('Attachment not found.');
    const reply = {mime: 'image/png', base64: Buffer.from(`png:${path.split('/')[3]}`).toString('base64')};
    return state.hold ? new Promise((resolve, reject) => held.push({path, resolve: () => resolve(reply), reject})) : reply;
  }
  return {};
};
const context = vm.createContext({console, URL: Object.assign(function () {}, {createObjectURL: () => { const url = `blob:preview-${blobUrls.created.length + 1}`; blobUrls.created.push(url); return url; },
    revokeObjectURL: url => blobUrls.revoked.push(url)}), Blob, Uint8Array, atob, TextEncoder, TextDecoder, JSON, Date, encodeURIComponent, Promise, Set, Map,
  setTimeout, document: {createElement: el, body: bodyEl, querySelector: selector => controls[selector] || null}, matchMedia: () => ({matches: state.coarse})});
const stubs = {'api.js': {connected: () => true, sessionClient: () => client, onUserReset: () => () => {}},
  'native.js': {available: () => state.native, cameraAvailable: async () => state.camera},
  'message-export.js': {deliver: async (blob, name, share) => { delivered.push({blob, name, share}); return 'saved'; }, actions: () => []},
  'attachment-upload.js': {upload: async (_client, file, update) => { update({id: 'img-1', state: 'PREPARING'}); return {id: 'img-1', name: file.name, state: 'READY', kind: 'image', usable: true, bytes: file.size}; }}};
const modules = new Map();
const get = async name => {
  if (!modules.has(name)) {
    const stub = stubs[name];
    modules.set(name, stub ? new vm.SyntheticModule(Object.keys(stub), function () { for (const [k, v] of Object.entries(stub)) this.setExport(k, v); }, {context})
      : new vm.SourceTextModule(await readFile(WEB + name, 'utf8'), {context, identifier: name}));
  }
  return modules.get(name);
};
const load = async name => {
  const module = await get(name);
  if (module.status === 'unlinked') await module.link(spec => get(spec.replace('./', '')));
  if (module.status === 'linked') await module.evaluate();
  return module.namespace;
};
const flush = () => new Promise(done => setImmediate(done));
const capability = await load('image-capability.js'), attachments = await load('chat-attachments.js'), view = await load('attachment-view.js'), contextModule = await load('chat-context.js');
const text = node => [node.textContent, ...node.children.map(text)].join(' ');

// 1. Gating: capability off hides the image and camera controls and shows the explanation.
attachments.bind(() => {}); await flush();
assert.equal(controls['#attach-image'].hidden, true); assert.equal(controls['#take-photo'].hidden, true); assert.equal(controls['#attachment-image-note'].hidden, false);
assert.equal(controls['#attach-file'].disabled, false, 'documents keep working');
// 2. Capability on: gallery button appears; the camera button needs a camera (LAN: touch device; app: a camera app).
state.caps = {imageInput: true, documentInput: true}; capability.set(state.caps); await flush();
assert.equal(controls['#attach-image'].hidden, false); assert.equal(controls['#attachment-image-note'].hidden, true); assert.equal(controls['#take-photo'].hidden, true, 'desktop browser: no camera button');
// The camera stays in the island whenever the device can capture, even when the loaded model lacks image input: it is dimmed and explains itself.
state.caps = {imageInput: false, documentInput: true}; state.coarse = true; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, false, 'touch LAN browser keeps the camera without an image model');
assert.equal(controls['#take-photo'].attrs['aria-disabled'], 'true', 'no image input: aria-disabled');
controls['#attachment-camera'].clicked = false; controls['#take-photo'].onclick();
assert.equal(controls['#attachment-camera'].clicked, false, 'tap without image input starts no capture');
assert.equal(controls['#attachment-note'].textContent, 'Load a model with image input to send photos.', 'tap explains the missing model');
capability.set({imageInput: true}); state.coarse = false; state.native = true; state.camera = false; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, true, 'app without a camera app: no button (hardware absence)');
capability.set({imageInput: true}); state.camera = true; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, false, 'app with a camera app: button shown');
assert.equal(controls['#take-photo'].attrs['aria-disabled'], 'true');
state.caps = {imageInput: true, documentInput: true}; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, false); assert.equal(controls['#take-photo'].attrs['aria-disabled'], 'false', 'image input: enabled');
// Leave the gate as the rest of the file expects: model enabled.
controls['#attachment-camera'].clicked = false; controls['#take-photo'].onclick();
assert.equal(controls['#attachment-camera'].clicked, true, 'enabled camera opens the capture input');
// 3. The camera uses a capture input (no getUserMedia anywhere in the page code).
assert.match(attachments.markup(), /id="attachment-camera" type="file" accept="image\/\*" capture="environment"/);
// The image gallery is a sheet row, not an island button: the island holds only the paperclip and the camera.
assert.doesNotMatch(attachments.markup().split('<dialog')[0], /id="attach-image"/);
// getUserMedia is allowed only for hands-free audio (voice-capture.js, microphone without video). Image capture never uses it.
const AUDIO_CAPTURE_MODULES = new Map([['voice-capture.js', 'hands-free microphone, audio constraints only'], ['dictation-transport.js', 'dictation: feature test only, capture goes through voice-capture.js']]);
for (const name of (await readdir(WEB)).filter(file => file.endsWith('.js'))) {
  const text = await readFile(WEB + name, 'utf8');
  if (text.includes('getUserMedia')) assert.ok(AUDIO_CAPTURE_MODULES.has(name), `${name} must not use getUserMedia`);
}
const microphoneText = await readFile(WEB + 'voice-capture.js', 'utf8');
assert.ok(!/\bvideo\s*:/.test(microphoneText), 'the microphone request never asks for video');
console.log(`getUserMedia permitted for audio only: ${[...AUDIO_CAPTURE_MODULES].map(([name, reason]) => `${name} (${reason})`).join('; ')}`);
// 4. A photo or gallery image goes through the same upload; its draft thumbnail comes from the prepared image, by owner-scoped id.
controls['#attachment-camera'].files = [{name: 'camera-photo.jpg', size: 2048}]; controls['#attachment-camera'].onchange(); await flush(); await flush();
assert.equal(attachments.ready(), true);
const draft = controls['#attachment-draft'].children[0]; assert.equal(draft.children[0].className, 'attachment-thumb'); assert.equal(draft.children[0].children[0].alt, 'Image camera-photo.jpg');
assert.ok(calls.includes('GET /api/attachments/img-1/image'));
assert.deepEqual(JSON.parse(JSON.stringify(attachments.take())), [{id: 'img-1', name: 'camera-photo.jpg', bytes: 2048, kind: 'image'}]);
// 5. Sent messages re-render the thumbnail from the stored reference; a deleted image says so; names never become markup.
const root = el(); const message = {attachments: [{id: 'img-1', name: '<b>x</b>.png', bytes: 9, kind: 'image'}, {id: 'doc-1', name: 'a.txt', bytes: 2048}]};
view.render(root, message); await flush();
const list = root.children[0]; assert.equal(list.children[0].className, 'attachment-thumb large'); assert.equal(list.children[0].children[0].alt, 'Image <b>x</b>.png'); assert.match(list.children[0].children[0].src, /^blob:preview-\d+$/);
assert.match(list.children[1].textContent, /a\.txt/);
state.missing = true; const gone = el(); view.render(gone, {attachments: [{id: 'img-2', name: 'old.png', bytes: 1, kind: 'image'}]}); await flush();
assert.match(gone.children[0].children[0].textContent, /no longer available/);
// 5b. Tapping a sent image opens the viewer with Save/Share for that stored image, blob-loaded by owner-scoped id.
state.missing = false; list.children[0].onclick(); await flush(); await flush();
const dialog = bodyEl.children.find(node => node.className === 'image-viewer');
assert.ok(dialog && dialog.open, 'image tap opens the viewer dialog');
assert.match(dialog.children[0].src, /^blob:preview-\d+$/, 'viewer shows the loaded image blob');
assert.deepEqual(dialog.children[1].children.map(button => button.textContent), ['Save image', 'Share', 'Close']);
const [saveButton, shareButton, closeButton] = dialog.children[1].children;
// 5c. Closing the viewer revokes its blob URL and clears the Save/Share target.
const shownUrl = dialog.children[0].src; state.hold = false;
saveButton.onclick(); await flush();
assert.equal(delivered.length, 1); assert.equal(delivered[0].name, '<b>x</b>.png', 'Save exports the shown image under its own name');
closeButton.onclick(); assert.equal(dialog.open, false, 'close button closes the viewer');
assert.ok(blobUrls.revoked.includes(shownUrl), 'closing the viewer revokes the blob URL');
saveButton.onclick(); shareButton.onclick(); await flush();
assert.equal(delivered.length, 1, 'after close, Save and Share have no target');
// 5d. A late reply for an earlier image does not replace the shown image or the Save/Share target (request token).
const holder = el(); const first = {id: 'img-a', name: 'first.png', bytes: 3, kind: 'image'}, second = {id: 'img-b', name: 'second.png', bytes: 4, kind: 'image'};
view.render(holder, {attachments: [first, second]}); await flush();
const [firstFrame, secondFrame] = holder.children[0].children; state.hold = true;
firstFrame.onclick(); secondFrame.onclick();
heldFor('img-b').resolve(); await flush();
const secondUrl = dialog.children[0].src, created = blobUrls.created.length;
heldFor('img-a').resolve(); await flush(); state.hold = false;
assert.equal(dialog.children[0].src, secondUrl, 'late reply for the first image keeps the second image shown');
assert.equal(blobUrls.created.length, created, 'late reply for the first image creates no blob URL');
saveButton.onclick(); await flush();
assert.equal(delivered.at(-1).name, 'second.png'); assert.equal(await delivered.at(-1).blob.text(), 'png:img-b', 'Save exports the second image, not the late first one');
// 5e. A rejected load for a stale request does not overwrite the note of the current one.
const other = el(); const third = {id: 'img-c', name: 'third.png', bytes: 3, kind: 'image'}, fourth = {id: 'img-d', name: 'fourth.png', bytes: 4, kind: 'image'};
view.render(other, {attachments: [third, fourth]}); await flush();
const [thirdFrame, fourthFrame] = other.children[0].children;
state.hold = true; thirdFrame.onclick(); fourthFrame.onclick();
heldFor('img-d').reject(Error('Fourth image failed.')); await flush();
assert.equal(dialog.children[2].textContent, 'Fourth image failed.');
heldFor('img-c').reject(Error('Third image failed.')); await flush();
assert.equal(dialog.children[2].textContent, 'Fourth image failed.', 'stale rejection does not overwrite the note');
state.hold = false;
// 6. Rejection reasons from preparation are shown, never hidden; failed chips are marked.
const failed = el(); view.paint(failed, [{name: 'bad.png', bytes: 100, state: 'FAILED', reason: 'The image is truncated.'}], () => {});
assert.match(text(failed), /The image is truncated\./); assert.equal(failed.children[0].className, 'attachment-chip failed');
// 7. A model change drops draft images (and deletes them on the node) and history turns stop carrying image ids.
state.caps = {imageInput: true, documentInput: true}; capability.set({imageInput: false}); capability.set(state.caps); await flush();
controls['#attachment-image'].files = [{name: 'g.png', size: 10}]; controls['#attachment-image'].onchange(); await flush(); await flush();
assert.equal(attachments.pending(), true); calls.length = 0;
capability.set({imageInput: false}); await flush();
assert.equal(attachments.pending(), false); assert.ok(calls.includes('DELETE /api/attachments/img-1')); assert.match(controls['#attachment-note'].textContent, /does not accept images/);
assert.equal(controls['#attach-image'].hidden, true); assert.equal(controls['#take-photo'].hidden, false, 'camera stays while the model lacks images'); assert.equal(controls['#take-photo'].attrs['aria-disabled'], 'true');
const history = [{type: 'user', text: 'What is this?', attachments: [{id: 'img-1', kind: 'image'}, {id: 'doc-1'}]}, {type: 'assistant', text: 'A cat.', complete: true}, {type: 'user', text: 'Color?'}];
const ids = () => contextModule.prepare(history, {}).body.messages[0].attachments;
assert.deepEqual(ids(), ['doc-1'], 'text-only model: the image id stays out of the request'); capability.set({imageInput: true});
assert.deepEqual(ids(), ['img-1', 'doc-1'], 'vision model: later turns keep their images');
// 8. Paperclip chooser: one available kind opens its picker directly; two open the sheet; unavailable kinds have no row.
const paperclip = controls['#attach-file'], sheet = controls['#attach-sheet'], documentPicker = controls['#attachment-file'], imagePicker = controls['#attachment-image'];
const documentRow = controls['#attach-sheet-document'], imageRow = controls['#attach-image'], cancel = controls['#attach-sheet-close'];
let cleanup = null;
const rebind = async caps => { state.caps = caps; capability.set(caps); cleanup?.(); cleanup = attachments.bind(() => {}); await flush(); await flush(); };
const reset = () => { documentPicker.clicked = imagePicker.clicked = false; paperclip.focused = false; };
await rebind({imageInput: false, documentInput: true});
assert.equal(paperclip.disabled, false); assert.equal(paperclip.attrs['aria-label'], 'Attach document', 'one kind: labelled with that kind');
assert.equal(paperclip.attrs['aria-haspopup'], undefined, 'one kind: no popup semantics');
reset(); paperclip.onclick(); assert.equal(documentPicker.clicked, true, 'one kind: the document picker opens directly'); assert.equal(sheet.open, false);
assert.equal(imageRow.hidden, true, 'image row hidden without image support'); assert.equal(documentRow.hidden, false);
await rebind({imageInput: true, documentInput: false});
reset(); paperclip.onclick(); assert.equal(imagePicker.clicked, true, 'image only: the image picker opens directly'); assert.equal(sheet.open, false);
assert.equal(paperclip.attrs['aria-label'], 'Attach image'); assert.equal(documentRow.hidden, true, 'document row hidden when the node refuses documents');
await rebind({imageInput: false, documentInput: false});
assert.equal(paperclip.disabled, true, 'no kind: the paperclip is disabled'); assert.equal(paperclip.title, 'Attachments are unavailable on this node');
paperclip.onclick(); assert.equal(sheet.open, false, 'disabled paperclip opens nothing');
await rebind({imageInput: true, documentInput: true});
assert.equal(paperclip.attrs['aria-label'], 'Attach'); assert.equal(paperclip.attrs['aria-haspopup'], 'dialog'); assert.equal(paperclip.attrs['aria-controls'], 'attach-sheet');
assert.equal(paperclip.attrs['aria-expanded'], 'false'); assert.equal(documentRow.hidden, false); assert.equal(imageRow.hidden, false, 'two kinds: both rows shown');
reset(); paperclip.onclick(); assert.equal(sheet.open, true, 'two kinds: the sheet opens'); assert.equal(paperclip.attrs['aria-expanded'], 'true');
assert.equal(documentRow.focused, true, 'the first available row takes focus');
imageRow.onclick(); assert.equal(sheet.open, false, 'choosing a row closes the sheet'); assert.equal(imagePicker.clicked, true, 'the row opens its picker');
assert.equal(paperclip.attrs['aria-expanded'], 'false'); assert.equal(paperclip.focused, true, 'focus returns to the paperclip');
reset(); paperclip.onclick(); sheet.close(); assert.equal(sheet.open, false, 'Escape (native close) closes the sheet');
assert.equal(paperclip.attrs['aria-expanded'], 'false'); assert.equal(paperclip.focused, true);
paperclip.onclick(); cancel.onclick(); assert.equal(sheet.open, false, 'Cancel closes the sheet');
paperclip.onclick(); sheet.onclick({target: sheet}); assert.equal(sheet.open, false, 'a tap outside closes the sheet');
paperclip.onclick(); sheet.onclick({target: el()}); assert.equal(sheet.open, true, 'a tap inside keeps the sheet open');
documentRow.onclick(); assert.equal(documentPicker.clicked, true, 'document row opens the document picker');
paperclip.onclick(); capability.set({imageInput: false}); await flush();
assert.equal(sheet.open, false, 'losing image support while the sheet is open closes it (one kind left)');
assert.equal(imageRow.hidden, true); assert.equal(paperclip.attrs['aria-haspopup'], undefined);
// 9. The camera stays a direct action beside the paperclip, shown only when available (checked above in 2 and 7).
console.log('Attach chooser checks passed: one kind opens directly, two open the sheet, hidden rows, Escape/Cancel/outside close, focus return');
console.log('Image attachment checks passed: gating, camera input, draft and message thumbnails, viewer close and stale replies, rejection reasons, model-change cleanup, history ids');

// Image attachments: capability gating (gallery, camera), draft and message rendering, history for a text-only model.
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {readFile, readdir} from 'node:fs/promises';
const WEB = new URL('../web/', import.meta.url).pathname, calls = [];
// Dialog mock: like a browser, close() on an open dialog fires a 'close' event to its listeners.
const el = (tag = 'div') => ({tag, children: [], attrs: {}, hidden: false, disabled: false, className: '', textContent: '', files: [], value: '', src: '', alt: '', open: false, listeners: {},
  classList: {add() {}}, setAttribute(k, v) { this.attrs[k] = v; }, append(...items) { this.children.push(...items); }, replaceChildren() { this.children = []; },
  addEventListener(type, listener) { (this.listeners[type] ||= []).push(listener); },
  remove() { this.removed = true; }, click() { this.clicked = true; }, showModal() { this.open = true; },
  close() { if (!this.open) return; this.open = false; for (const listener of this.listeners.close || []) listener({type: 'close'}); }});
const blobUrls = {created: [], revoked: []}, delivered = [], held = [], heldFor = name => held.find(entry => entry.path.includes(`/${name}/`));
const bodyEl = el('body');
const controls = Object.fromEntries(['#attach-file', '#attachment-file', '#attach-image', '#attachment-image', '#take-photo', '#attachment-camera', '#attachment-image-note', '#attachment-note', '#attachment-draft'].map(key => [key, el()]));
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
capability.set({imageInput: false}); state.coarse = true; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, false, 'touch LAN browser offers the capture input');
capability.set({imageInput: false}); state.coarse = false; state.native = true; state.camera = false; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, true, 'app without a camera app: no button');
capability.set({imageInput: false}); state.camera = true; capability.set(state.caps); await flush();
assert.equal(controls['#take-photo'].hidden, false, 'app with a camera app: button shown');
// 3. The camera uses a capture input (no getUserMedia anywhere in the page code).
assert.match(attachments.markup(), /id="attachment-camera" type="file" accept="image\/\*" capture="environment"/);
for (const name of (await readdir(WEB)).filter(file => file.endsWith('.js'))) assert.ok(!(await readFile(WEB + name, 'utf8')).includes('getUserMedia'), `${name} must not use getUserMedia`);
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
assert.equal(controls['#attach-image'].hidden, true); assert.equal(controls['#take-photo'].hidden, true);
const history = [{type: 'user', text: 'What is this?', attachments: [{id: 'img-1', kind: 'image'}, {id: 'doc-1'}]}, {type: 'assistant', text: 'A cat.', complete: true}, {type: 'user', text: 'Color?'}];
const ids = () => contextModule.prepare(history, {}).body.messages[0].attachments;
assert.deepEqual(ids(), ['doc-1'], 'text-only model: the image id stays out of the request'); capability.set({imageInput: true});
assert.deepEqual(ids(), ['img-1', 'doc-1'], 'vision model: later turns keep their images');
console.log('Image attachment checks passed: gating, camera input, draft and message thumbnails, viewer close and stale replies, rejection reasons, model-change cleanup, history ids');

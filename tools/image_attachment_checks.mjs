// Image attachments: capability gating (gallery, camera), draft and message rendering, history for a text-only model.
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {readFile, readdir} from 'node:fs/promises';
const WEB = new URL('../web/', import.meta.url).pathname, calls = [];
const el = (tag = 'div') => ({tag, children: [], attrs: {}, hidden: false, disabled: false, className: '', textContent: '', files: [], value: '', src: '', alt: '', open: false,
  classList: {add() {}}, setAttribute(k, v) { this.attrs[k] = v; }, append(...items) { this.children.push(...items); }, replaceChildren() { this.children = []; },
  remove() { this.removed = true; }, click() { this.clicked = true; }, showModal() { this.open = true; }, close() { this.open = false; }});
const bodyEl = el('body');
const controls = Object.fromEntries(['#attach-file', '#attachment-file', '#attach-image', '#attachment-image', '#take-photo', '#attachment-camera', '#attachment-image-note', '#attachment-note', '#attachment-draft'].map(key => [key, el()]));
const state = {coarse: false, native: false, camera: false, caps: {imageInput: false, documentInput: true}, missing: false};
const client = async (path, options = {}) => {
  calls.push(`${options.method || 'GET'} ${path}`);
  if (path === '/api/capabilities') return state.caps;
  if (path.endsWith('/image')) { if (state.missing) throw Error('Attachment not found.'); return {mime: 'image/png', base64: Buffer.from('png').toString('base64')}; }
  return {};
};
const context = vm.createContext({console, URL: Object.assign(function () {}, {createObjectURL: () => 'blob:preview', revokeObjectURL() {}}), Blob, Uint8Array, atob, TextEncoder, TextDecoder, JSON, Date, encodeURIComponent, Promise, Set, Map,
  setTimeout, document: {createElement: el, body: bodyEl, querySelector: selector => controls[selector] || null}, matchMedia: () => ({matches: state.coarse})});
const stubs = {'api.js': {connected: () => true, sessionClient: () => client},
  'native.js': {available: () => state.native, cameraAvailable: async () => state.camera},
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
const list = root.children[0]; assert.equal(list.children[0].className, 'attachment-thumb large'); assert.equal(list.children[0].children[0].alt, 'Image <b>x</b>.png'); assert.equal(list.children[0].children[0].src, 'blob:preview');
assert.match(list.children[1].textContent, /a\.txt/);
state.missing = true; const gone = el(); view.render(gone, {attachments: [{id: 'img-2', name: 'old.png', bytes: 1, kind: 'image'}]}); await flush();
assert.match(gone.children[0].children[0].textContent, /no longer available/);
// 5b. Tapping a sent image opens the viewer with Save/Share for that stored image, blob-loaded by owner-scoped id.
state.missing = false; list.children[0].onclick(); await flush(); await flush();
const dialog = bodyEl.children.find(node => node.className === 'image-viewer');
assert.ok(dialog && dialog.open, 'image tap opens the viewer dialog');
assert.equal(dialog.children[0].src, 'blob:preview', 'viewer shows the loaded image blob');
assert.deepEqual(dialog.children[1].children.map(button => button.textContent), ['Save image', 'Share', 'Close']);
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
console.log('Image attachment checks passed: gating, camera input, draft and message thumbnails, rejection reasons, model-change cleanup, history ids');

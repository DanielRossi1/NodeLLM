// The way back from an image model: master-only control, last-chosen text reload, notice, LAN owner note, one prompt surface.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { bind } from '../web/image-chat.js';
import { backToText, NO_TEXT_MODEL, OWNER_NOTE } from '../web/image-back-to-text.js';
import { installDom } from './image_chat_dom.mjs';

const { section } = installDom();
const events = [];
globalThis.window = { dispatchEvent: event => events.push(event.type) };
const text = node => node.children.map(child => child.textContent).join('');
const fakeClient = (library, failUnload = null) => {
  const calls = [];
  const client = () => async (path, options) => {
    calls.push(`${options?.method || 'GET'} ${path}${options?.body ? ` ${options.body}` : ''}`);
    if (path === '/api/admin/models' && !options) return library;
    if (path === '/api/admin/models/unload' && failUnload) throw new Error(failUnload);
    if (path.endsWith('/load') || path === '/api/admin/models/unload') return { loading: true };
    throw new Error(`unexpected ${path}`);
  };
  return { client, calls };
};

// 1. One prompt surface: the dock is offered only with an image model and no text model.
generation.set({ models: [{ id: 'txt' }], imageModel: { id: 'sd15', name: 'SD', family: 'sd1' } });
assert.equal(generation.imageModel(), null, 'a loaded text model suppresses the image dock even if an image model is reported');
assert.equal(generation.textModelLoaded(), true, 'text presence is tracked for the notice');
generation.set({ models: [], imageModel: { id: 'sd15', name: 'SD', family: 'sd1' } });
assert.equal(generation.imageModel()?.id, 'sd15', 'image model alone offers the dock');
assert.equal(generation.textModelLoaded(), false);

// 2. LAN client: no load/unload control, only the owner note.
const lan = bind({ client: () => { throw new Error('LAN clients never call admin routes'); }, busy: () => false, record: () => ({}), beginImage: async () => {}, replaceImage: async () => {} });
const dock = section.children.find(child => child.id === 'image-dock');
const row = dock.findTag('form').children.find(child => child.className === 'image-back-row');
const button = row.children.find(child => child.id === 'image-back-to-text');
const owner = row.children.find(child => child.id === 'image-owner-note');
assert.equal(button.hidden, true, 'LAN clients see no load/unload control');
assert.equal(owner.hidden, false, 'LAN clients see the owner note');
assert.equal(owner.textContent, OWNER_NOTE);
assert.match(owner.textContent, /node owner switches models/, 'note says the node owner switches models');
const notice = section.children.find(child => child.id === 'text-return-notice');
assert.ok(notice && notice.hidden, 'notice is mounted above the composer and hidden at start');
lan.cleanup();
assert.equal(section.children.includes(notice), false, 'cleanup removes the notice');

// 3. Master with a last-chosen text model: unload, then load that model.
const master = fakeClient({ lastChosen: 'txt-1', models: [] });
const withText = backToText({ client: master.client, master: true });
assert.equal(withText.row.children[0].hidden, false, 'master sees the Back to text chat button');
assert.equal(withText.row.children[1].hidden, true, 'master does not see the owner note');
await withText.row.children[0].onclick();
assert.deepEqual(master.calls, [
  'GET /api/admin/models',
  'POST /api/admin/models/unload {}',
  'POST /api/admin/models/txt-1/load {}',
], 'unload first, then load exactly the last chosen text model');
assert.equal(withText.notice.hidden, false, 'a loading notice is shown');
assert.equal(text(withText.notice), 'Loading the text model…');
assert.equal(withText.row.children[0].disabled, false, 'the button is enabled again after the action');
generation.set({ models: [{ id: 'txt-1' }], imageModel: null });
assert.equal(withText.notice.hidden, true, 'the notice clears once a text model is loaded');
withText.cleanup();

// 4. Master without a last-chosen text model: unload only, notice names Models with a link.
const none = fakeClient({ lastChosen: null, models: [] });
const withoutText = backToText({ client: none.client, master: true });
await withoutText.row.children[0].onclick();
assert.deepEqual(none.calls, ['GET /api/admin/models', 'POST /api/admin/models/unload {}'], 'no load when no text model is known');
assert.equal(withoutText.notice.hidden, false);
assert.equal(text(withoutText.notice), `${NO_TEXT_MODEL}Models`, 'notice reads: No text model loaded — pick one in Models');
const link = withoutText.notice.children[1];
assert.equal(link.href, '#models', 'Models is a link');
let prevented = false;
link.onclick({ preventDefault() { prevented = true; } });
assert.equal(prevented, true, 'link does not navigate the page');
assert.ok(events.includes('nodellm:open-models'), 'link asks the app to open Models');
withoutText.cleanup();

// 5. A refused unload is shown as the node reports it; the button is re-enabled.
const refused = fakeClient({ lastChosen: 'txt-1', models: [] }, 'A model task is running');
const failing = backToText({ client: refused.client, master: true });
await failing.row.children[0].onclick();
assert.equal(text(failing.notice), 'A model task is running', 'the node message is shown');
assert.deepEqual(refused.calls, ['GET /api/admin/models', 'POST /api/admin/models/unload {}'], 'no load after a refused unload');
assert.equal(failing.row.children[0].disabled, false);
failing.cleanup();

console.log('Image back-to-text checks passed: one prompt surface, LAN owner note, master unload and last-text reload, no-text notice, refused unload');

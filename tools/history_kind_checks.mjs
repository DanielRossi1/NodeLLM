// Chat kinds in the history drawer and chat: default and saved filter, counts, search across kinds, icons, banners,
// an image exchange never joins a text chat, and a text prompt never joins an image chat.
import assert from 'node:assert/strict';
import {kindOf, validFilter, defaultFilter, mismatchBanner, isImageRow} from '../web/chat-kind.js';
import {effectiveFilter, savedFilter, rememberFilter, visibleChats, kindCounts, kindLabel} from '../web/history-kind.js';
import * as history from '../web/chat-history.js';

const chats = [
  {id: 't1', title: 'Plain question', archived: false, kind: 'text'},
  {id: 'i1', title: 'Cat picture', archived: false, kind: 'image'},
  {id: 'legacy', title: 'Old chat without a kind', archived: false},
  {id: 'ia', title: 'Archived pictures', archived: true, kind: 'image'},
];

// Kinds: a chat without a kind is text; only the two kinds are filters.
assert.equal(kindOf({kind: 'image'}), 'image');
assert.equal(kindOf({}), 'text', 'a chat without a kind is a text chat');
assert.equal(validFilter('image'), 'image');
assert.equal(validFilter('video'), null, 'unknown saved filters fall back to the default');
assert.equal(validFilter(''), null);

// Default filter: the kind of the loaded model, otherwise All; a saved choice wins.
assert.equal(defaultFilter({imageModel: true, textModel: false}), 'image');
assert.equal(defaultFilter({imageModel: false, textModel: true}), 'text');
assert.equal(defaultFilter({imageModel: false, textModel: false}), 'all');
assert.equal(effectiveFilter(null, {imageModel: true, textModel: false}), 'image', 'default follows the image model');
assert.equal(effectiveFilter('all', {imageModel: true, textModel: false}), 'all', 'a saved All beats the model default');
assert.equal(effectiveFilter('text', {imageModel: false, textModel: false}), 'text');

// Saved filter survives sign-in reads and is remembered by choice.
rememberFilter('text');
assert.equal(savedFilter(), 'text');
rememberFilter('nonsense');
assert.equal(savedFilter(), null, 'an invalid stored value is ignored');

// Filter rows: a plain browse follows the filter; archived view respects it too.
assert.deepEqual(visibleChats(chats, false, '', [], 'image').map(c => c.id), ['i1']);
assert.deepEqual(visibleChats(chats, false, '', [], 'text').map(c => c.id), ['t1', 'legacy']);
assert.deepEqual(visibleChats(chats, true, '', [], 'image').map(c => c.id), ['ia']);
assert.deepEqual(visibleChats(chats, true, '', [], 'text').map(c => c.id), []);
// A search covers every kind: the filter does not hide matches of another kind.
assert.deepEqual(visibleChats(chats, false, 'pictures', [], 'text').map(c => c.id), [], 'an active search shows matches of every kind');
assert.deepEqual(visibleChats(chats, false, 'cat', [], 'text').map(c => c.id), ['i1'], 'search matches an image chat while the text filter is selected');
// Counts per filter for the current scope, before the kind filter.
assert.deepEqual(kindCounts(chats, false, '', []), {all: 3, text: 2, image: 1});
assert.deepEqual(kindCounts(chats, true, '', []), {all: 1, text: 0, image: 1});
assert.deepEqual(kindCounts(chats, false, 'cat', []), {all: 1, text: 0, image: 1});
assert.equal(kindLabel({kind: 'image'}), 'Image chat');
assert.equal(kindLabel({}), 'Text chat');

// Banners: only a mismatch is announced; the banner text names the way out.
assert.equal(mismatchBanner('image', true), '', 'an image chat with an image model needs no banner');
assert.equal(mismatchBanner('text', false), '', 'a text chat with a text model needs no banner');
assert.equal(mismatchBanner('image', false), 'This is an image chat. Load an image model to generate more.');
assert.equal(mismatchBanner('text', true), 'This is a text chat. Generating an image starts a new image chat.');

// Image rows: a pending job or a generated image on an answer; a user's attached image is input, not an image exchange.
assert.equal(isImageRow({type: 'assistant', imageJob: true, complete: false}), true);
assert.equal(isImageRow({type: 'assistant', attachments: [{id: 'a'}]}), true);
assert.equal(isImageRow({type: 'user', attachments: [{id: 'a', kind: 'image'}]}), false, 'a user image is vision input');
assert.equal(isImageRow({type: 'assistant', text: 'plain'}), false);

// Kind icons: the drawer row carries the chat or image icon with an accessible label.
const attributes = () => new Map();
globalThis.document = {createElementNS: (_namespace, tag) => ({tag, children: [], attrs: attributes(), setAttribute(k, v) { this.attrs.set(k, v); }, append(c) { this.children.push(c); }})};
const {navigationIcon} = await import('../web/navigation-icons.js');
const imageIcon = navigationIcon('image', 'Image chat');
assert.equal(imageIcon.attrs.get('role'), 'img');
assert.equal(imageIcon.attrs.get('aria-label'), 'Image chat');
assert.equal(imageIcon.attrs.get('aria-hidden'), 'false', 'a labelled icon is not hidden');
assert.equal(navigationIcon('chat').attrs.get('aria-hidden'), 'true', 'decorative icons stay hidden');
assert.equal(navigationIcon('chat').attrs.has('role'), false);

// Composer and banner in the open chat: an image chat without an image model is read-only.
const composer = {hidden: false, toggleAttribute(name, on) { if (name === 'hidden') this.hidden = on; }};
const banner = {textContent: '', hidden: true};
globalThis.document = {querySelector: selector => (selector === '#composer' ? composer : selector === '#chat-kind-banner' ? banner : null)};
const view = await import('../web/chat-kind-view.js');
view.paintKind({kind: 'image', imageMode: false});
assert.equal(composer.hidden, true, 'no text composer in an image chat');
assert.equal(banner.hidden, false);
assert.equal(banner.textContent, 'This is an image chat. Load an image model to generate more.');
assert.equal(view.isImageChatOpen(), true);
view.paintKind({kind: 'text', imageMode: true});
assert.equal(composer.hidden, true, 'the image dock replaces the composer for a text chat');
assert.equal(banner.textContent, 'This is a text chat. Generating an image starts a new image chat.');
view.paintKind({kind: 'text', imageMode: false});
assert.equal(composer.hidden, false, 'a text chat with a text model keeps its composer');
assert.equal(banner.hidden, true);
assert.equal(view.isImageChatOpen(), false);

// Message actions in an image chat: no edit or regenerate, so no text answer can start inside it.
globalThis.document = {querySelector: () => null, querySelectorAll: () => [], addEventListener() {}};
const actions = await import('../web/message-actions.js');
view.paintKind({kind: 'image', imageMode: true});
assert.deepEqual(actions.available({type: 'user', text: 'draw a cat'}), ['copy', 'delete'], 'an image prompt cannot be edited into a text chat');
assert.deepEqual(actions.available({type: 'assistant', imageJob: true, complete: true}), ['delete']);
assert.deepEqual(actions.available({type: 'assistant', complete: false, imageJob: true, jobId: 'j'}), [], 'a running image cannot be deleted from the list');
view.paintKind({kind: 'text', imageMode: false});
assert.deepEqual(actions.available({type: 'assistant', text: 'hi', complete: true}), ['copy', 'read', 'regenerate', 'delete'], 'text chats keep their actions');

// Chat history: a chat keeps its kind once saved; an empty unsaved chat may take the kind of its first exchange.
globalThis.window = {};
history.reset();
assert.equal(history.chatKind(), null);
assert.equal(history.claim('text', true), true, 'a new chat takes the mode kind');
assert.equal(history.claim('image', false), false, 'a text chat with messages refuses an image exchange');
assert.equal(history.claim('image', true), true, 'an empty unsaved chat adopts the kind of its first exchange');
assert.equal(history.claim('text', false), false, 'the adopted kind then stays');
history.reset();
assert.equal(history.claim('image', true), true, 'a new chat in image mode is an image chat');
assert.equal(history.chatKind(), 'image');

// Image exchange: a new image chat starts before the placeholder is recorded, so the exchange never joins a text chat.
const order = [];
const {bind} = await import('../web/image-chat.js');
const {installDom} = await import('./image_chat_dom.mjs');
const {fakeChat} = await import('./image_pending_fixture.mjs');
const {section} = installDom();
const generation = await import('../web/image-generation.js');
const chat = fakeChat();
generation.set({imageModel: {id: 'sd15', name: 'SD 1.5 fixture', family: 'sd1'}});
let posts = 0;
const image = bind({
  client: () => async (path) => {
    if (path === '/api/images/generate') { posts++; return {id: 'job9', state: 'QUEUED'}; }
    return {id: 'job9', state: 'COMPLETED', progress: 1, imageId: 'img9', seed: 1, width: 512, height: 512, steps: 20, bytes: 1};
  },
  busy: () => false,
  record: (...args) => { order.push('record'); return chat.record(...args); },
  beginImage: chat.begin, replaceImage: chat.replace,
  startImage: async () => { order.push('startImage'); },
});
const dock = section.children.find(c => c.id === 'image-dock');
const form = dock.findTag('form');
dock.find('image-prompt').value = 'a cat';
const first = form.onsubmit({preventDefault() {}});
const second = form.onsubmit({preventDefault() {}}); // a double submit during the new-chat step must start nothing
await Promise.all([first, second]);
assert.deepEqual(order.slice(0, 2), ['startImage', 'record'], 'the image chat is started before the exchange is recorded');
assert.equal(posts, 1, 'a double submit starts one generation');
image.cleanup();

console.log('History kind checks passed: default and saved filter, counts, search across kinds, icons, banners, read-only image chat, no cross-append');

// Regression: sign-out, a key change, a revoked key and the next user's session must leave nothing of user A visible or sent.
// Every module with per-user memory registers onUserReset; a client captured under A's key refuses after the reset.
import assert from 'node:assert/strict';
const A = 'a'.repeat(72), B = 'b'.repeat(72), bearer = key => `Bearer ${key}`;
const store = new Map(), sent = [], revokedKeys = new Set(), revoked = [];
globalThis.localStorage = { getItem: key => store.get(key) ?? null, setItem: (key, value) => store.set(key, String(value)), removeItem: key => store.delete(key) };
globalThis.location = { origin: 'https://client.test:8080' };
const json = body => new Response(JSON.stringify(body), { status: 200 });
globalThis.fetch = async (path, options = {}) => {
  const auth = options.headers?.Authorization ?? '';
  sent.push({ path, auth });
  const key = auth.replace('Bearer ', '');
  if (key !== A && key !== B) return new Response(JSON.stringify({ code: 'KEY_REVOKED', message: 'Revoked' }), { status: 401 });
  if (revokedKeys.has(key)) return new Response(JSON.stringify({ code: 'KEY_REVOKED', message: 'Revoked' }), { status: 401 });
  const user = key === A ? 'A' : 'B';
  if (path === '/api/session') return json({ userId: user, role: 'USER' });
  if (path === '/api/sandbox/languages') return json({ languages: [{ id: user === 'A' ? 'lua' : 'python', label: user, extensions: [user === 'A' ? 'lua' : 'py'] }] });
  if (path === '/api/tools/runs' && options.method === 'POST') return json({ id: `run-${user}`, state: 'RUNNING' });
  if (path.startsWith('/api/tools/runs/')) return json({ id: `run-${user}`, state: 'RUNNING' });
  if (path === '/api/admin/tool-approvals') return json({ approvals: [] });
  if (path.startsWith('/api/attachments/')) return json({ base64: 'iVBORw0KGgo=', mime: 'image/png' });
  if (path === '/api/profile') return json({ historyEnabled: true, thinkingEffort: user === 'A' ? 'high' : 'auto' });
  if (path === '/api/capabilities') return json({ models: [], imageModel: { id: `img-${user}`, name: `Image ${user}` } });
  if (path === '/api/tools') return json({ tools: [] });
  if (path.endsWith('/branches')) return json({ branches: [] });
  if (path.startsWith('/api/chats/')) return json({ id: `chat-${user}`, title: `${user} chat`, messages: [{ type: 'user', text: `private ${user}` }], version: 1 });
  return json({});
};
const created = [], revokedUrls = [];
URL.createObjectURL = () => { const url = `blob:${created.length}`; created.push(url); return url; };
URL.revokeObjectURL = url => { revokedUrls.push(url); };
const field = () => ({ textContent: '', hidden: false, disabled: false, value: '', title: '', className: '', dataset: {}, parentElement: null, onclick: null,
  style: {}, classList: { add() {}, remove() {}, toggle() {} }, addEventListener() {}, removeEventListener() {}, append(...items) { this.kids = [...(this.kids || []), ...items]; }, replaceChildren() {},
  remove() {}, focus() {}, scrollIntoView() {}, showModal() { this.open = true; }, close() { this.open = false; }, setAttribute() {}, querySelector: () => field() });
globalThis.document = { createElement: field, querySelector: () => field(), body: field(), addEventListener() {}, removeEventListener() {} };
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
const api = await import('../web/api.js');
const sandbox = await import('../web/sandbox-languages.js');
const hub = await import('../web/model-hub-session.js');
const images = await import('../web/attachment-image.js');
const draft = await import('../web/chat-draft.js');
const capability = await import('../web/image-capability.js');
const context = await import('../web/work-context.js');
const workRun = await import('../web/work-run.js');
const approvals = await import('../web/tool-approvals.js');
const EMPTY_HUB = { query: '', repositories: null, repo: null, variants: null };
const sentWith = (key, from = 0) => sent.slice(from).filter(entry => entry.auth === bearer(key));

// User A fills every per-user holder.
store.set('nodellm-theme', 'dark');
await api.connect(A, { remember: true });
const clientA = api.sessionClient();
assert.deepEqual((await sandbox.sandboxLanguages(clientA)).map(language => language.id), ['lua']);
hub.rememberSearch('secret-search-A', [{ id: 'repo-A' }]); hub.rememberVariants('repo-A', { files: [] });
images.thumb({ id: 'att-A', name: 'a.png' }, false, clientA); await wait(5);
assert.equal(created.length, 1, 'A preview exists');
const input = { value: '', style: {}, scrollHeight: 0, listener: null, addEventListener(type, fn) { this.listener = fn; }, removeEventListener() {}, focus() {} };
document.querySelector = selector => selector === '#prompt' ? input : field();
draft.bind();
input.value = 'private text of A'; input.listener();
capability.set({ imageInput: true });
context.select('work', 'project-A', true);
const runRoot = { querySelector: () => field() };
const runs = workRun.bind(runRoot, clientA);
await runs.start('a.py', 'print(1)');
assert.equal(workRun.busy(), true, 'A has a run in progress');
approvals.bind();
await wait(20);
assert.ok(sentWith(A).length > 0, 'A sent requests before sign-out');

// Sign-out: memory is dropped, the remembered key is removed, the theme (global) stays, and pollers stop sending A's key.
assert.equal(api.disconnect(), true);
const mark = sent.length;
await wait(0);
assert.deepEqual(hub.hubSession(), EMPTY_HUB);
assert.ok(revokedUrls.includes(created[0]), 'the previous user preview URL is revoked');
assert.equal(capability.imageInput(), false);
assert.equal(context.state().mode, 'chat');
assert.equal(workRun.busy(), false);
assert.equal(store.has('nodellm-client-access-v1'), false, 'the saved key is removed');
assert.equal(store.get('nodellm-theme'), 'dark', 'theme is global and survives sign-out');
await assert.rejects(clientA('/api/sandbox/languages'), { code: 'SESSION_ENDED' });
await wait(2300);
assert.deepEqual(sentWith(A, mark), [], 'no request with A key after sign-out (polls cancelled)');
assert.equal(sent.length, mark, 'nothing at all is sent after sign-out');

// User B signs in: sees only its own list and nothing of A.
await api.connect(B, { remember: true });
assert.deepEqual((await sandbox.sandboxLanguages(api.sessionClient())).map(language => language.id), ['python']);
assert.deepEqual(hub.hubSession(), EMPTY_HUB);
assert.equal(sentWith(A, mark).length, 0);
assert.equal(draft.pending(), false, 'the composer of A is empty');

// A key revoked on the node: the browser forgets it and drops B's memory too.
hub.rememberSearch('secret-search-B', [{ id: 'repo-B' }]);
revokedKeys.add(B);
await assert.rejects(api.sessionClient()('/api/session'), error => error.status === 401);
assert.equal(api.connected(), false);
assert.equal(store.has('nodellm-client-access-v1'), false, 'a revoked key is not kept');
assert.deepEqual(hub.hubSession(), EMPTY_HUB);
assert.equal(store.get('nodellm-theme'), 'dark');

// Switching user without signing out first: the previous user's search does not reach the new one.
revokedKeys.clear();
await api.connect(A); hub.rememberSearch('secret-search-A-2', [{ id: 'repo-A2' }]);
await api.connect(B); assert.deepEqual(hub.hubSession(), EMPTY_HUB);
// Holders the app keeps across screens: each one forgets A when the reset runs, and a request in flight for A ends quietly.
const historyStore = await import('../web/chat-history.js'), kinds = await import('../web/history-kind.js');
const nodeState = await import('../web/node-state.js'), generation = await import('../web/image-generation.js');
const attachmentView = await import('../web/attachment-view.js'), controls = await import('../web/tool-controls.js');
const { ConversationSession } = await import('../web/conversation-session.js');
const { JobSession } = await import('../web/job-session.js');
await api.connect(A);
await historyStore.load('chat-A');
assert.equal(historyStore.versions().id, 'chat-A', 'A has an open chat');
await nodeState.refresh();
assert.equal(generation.imageModel()?.id, 'img-A', 'A node snapshot is painted');
kinds.rememberFilter('image');
assert.equal(kinds.savedFilter(), 'image', 'A chose a kind filter');
// The + menu: the thinking effort A saved is the profile in memory until the reset.
globalThis.window ??= { addEventListener() {}, removeEventListener() {}, dispatchEvent() {} };
const toolNode = () => ({ ...field(), hidden: true, contains: () => false, setAttribute() {}, querySelectorAll: () => [], querySelector: () => field() });
const composer = new Map(['composer-plus', 'composer-menu', 'tool-selection-note', 'chat-effort', 'chat-effort-value', 'chat-approvals', 'chat-approvals-value'].map(id => [`#${id}`, toolNode()]));
const fieldBefore = document.querySelector;
document.querySelector = selector => composer.get(selector) ?? fieldBefore(selector);
const toolsCleanup = controls.bind();
await wait(20);
assert.equal(controls.preferences().thinkingEffort, 'high', 'A thinking effort is loaded');
// A viewer opened on A's image: its blob is revoked with the reset.
const holder = field();
attachmentView.render(holder, { attachments: [{ kind: 'image', id: 'att-V', name: 'v.png', bytes: 12 }] });
holder.kids[0].kids[0].onclick();
await wait(5);
// Pollers of A: a conversation run and a job, both waiting on their next tick.
const runPoll = new ConversationSession(api.sessionClient(), 'run-A').follow(() => {});
const jobPoll = new JobSession(api.sessionClient(), 'job-A').follow(() => {});
await wait(50);
const sentBeforeSignOut = sent.length;
assert.equal(api.disconnect(), true);
const outcomes = await Promise.all([runPoll, jobPoll].map(poll => poll.then(() => 'stopped', error => error)));
assert.deepEqual(outcomes, ['stopped', 'stopped'], 'pollers end quietly: no error is raised for the session that ended');
assert.equal(sent.length, sentBeforeSignOut, 'stopped pollers send nothing with A key');
assert.equal(historyStore.versions().id, null, 'the open chat of A is forgotten');
assert.equal(kinds.savedFilter(), null, 'the drawer kind filter of A is forgotten');
assert.equal(generation.imageModel(), null, 'the node snapshot of A is forgotten');
assert.equal(controls.preferences().thinkingEffort, 'auto', 'the + menu falls back to defaults');
assert.ok(created.length >= 3, 'the thumbnail and the viewer of A were both loaded');
assert.deepEqual(created.filter(url => !revokedUrls.includes(url)), [], 'every image blob of A is revoked, the viewer included');
toolsCleanup();
// A fresh sign-in resets once, and the reset already sees the new credential in place.
const resetSeen = [];
const offSeen = api.onUserReset(() => resetSeen.push(api.connected()));
await api.connect(A);
offSeen();
assert.deepEqual(resetSeen, [true], 'a fresh sign-in resets once, with the new credential in place');
// A run admitted after sign-out ends quietly and sends no run request: no DELETE carries A's key.
const runsAfter = workRun.bind({ querySelector: () => field() }, api.sessionClient());
const runMark = sent.length;
const admitted = runsAfter.start('a.py', 'print(2)');
api.disconnect();
assert.equal(await admitted, undefined, 'the start ends quietly when the user changed during admission');
assert.deepEqual(sent.slice(runMark).filter(entry => entry.path.startsWith('/api/tools/runs/')), [], 'no run request follows the sign-out');
console.log('User reset checks passed: sign-out, key switch and revoked key clear registered state, stop A polls and send no A key; fresh sign-in resets once; a run admitted after sign-out ends quietly');

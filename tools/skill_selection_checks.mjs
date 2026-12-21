// Composer skill selection: the default and the saved per-chat rule, the All/None rule and the sheet markup that opens the Skills page.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

globalThis.document = { querySelector: () => null, createElement: () => ({}) };
globalThis.window = { addEventListener() {}, removeEventListener() {} };
const { selectionOf, bulkSelection, refresh, restore, toggle, summary, request: skillRequest } = await import('../web/skill-selection.js');
const { markup: sheetMarkup, rowsKey } = await import('../web/skill-sheet.js');
const { markup: libraryMarkup } = await import('../web/skills-library.js');

const catalog = [
  { name: 'charts', defaultOn: true, source: 'packaged' },
  { name: 'code', defaultOn: false, source: 'packaged' },
  { name: 'budget-notes', defaultOn: true, source: 'own' },
];
// Default: every guide left on in the profile; a saved chat selection overrides it, in catalog order.
assert.deepEqual(selectionOf(catalog, null), ['charts', 'budget-notes']);
assert.deepEqual(selectionOf(catalog, new Set(['code', 'charts'])), ['charts', 'code']);
assert.deepEqual(selectionOf(catalog, new Set()), [], 'an empty saved selection means no guide');
assert.deepEqual(selectionOf(catalog, new Set(['gone'])), [], 'a name no longer offered is dropped');
// All and None produce the whole catalog or nothing; the sheet has the controls, rows container and Skills page link.
assert.deepEqual([...bulkSelection(catalog, true)], ['charts', 'code', 'budget-notes']);
assert.deepEqual([...bulkSelection(catalog, false)], []);
const sheet = sheetMarkup();
for (const id of ['skill-sheet', 'skill-sheet-title', 'skill-sheet-count', 'skill-sheet-all', 'skill-sheet-none', 'skill-sheet-list', 'skill-sheet-manage', 'skill-sheet-close'])
  assert.match(sheet, new RegExp(`id="${id}"`), `the sheet has #${id}`);
assert.match(sheet, /<dialog id="skill-sheet" class="skill-sheet" aria-labelledby="skill-sheet-title">/, 'the sheet is a labelled modal dialog');
assert.doesNotMatch(sheet, /<script|<img/i, 'the sheet template holds no node data');
assert.match(libraryMarkup(), /id="skill-editor"/, 'the Skills page has its editor');
// Restore and saves against a stubbed node: the saved selection applies, and rapid toggles persist in order.
const putOrder = [], putReleases = [];
let listed = catalog;
globalThis.fetch = (path, options = {}) => {
  const reply = data => Promise.resolve({ ok: true, status: 200, json: async () => data, headers: { get: () => null } });
  if (path === '/api/session') return reply({});
  if (path === '/api/skills') return reply({ skills: listed });
  if (options.method === 'PUT') {
    putOrder.push(JSON.parse(options.body).skills);
    return new Promise(resolve => putReleases.push(() => resolve({ ok: true, status: 200, json: async () => ({}), headers: { get: () => null } })));
  }
  return reply({ skills: ['code'] });
};
const api = await import('../web/api.js');
await api.connect('test-secret');
await refresh(true);
await restore('chat-1');
assert.deepEqual(skillRequest(), ['code'], 'restore applies the saved selection');
toggle('charts', true);
toggle('charts', false);
const tick = () => new Promise(resolve => setTimeout(resolve, 0));
await tick();
assert.equal(putOrder.length, 1, 'the second PUT waits for the first');
while (putReleases.length) { putReleases.shift()(); await tick(); }
assert.deepEqual(putOrder, [['charts', 'code'], ['code']], 'PUTs persist in toggle order');
// Wiring guards: opening a chat waits for its saved selection, and redraws keep the hold feedback class.
const chatSource = readFileSync(new URL('../web/chat.js', import.meta.url), 'utf8');
assert.match(chatSource, /await tools\.restoreSkills\(id\)/, 'chat opening waits for the saved selection');
assert.match(chatSource, /contains\?\.\('holding'\)\?' holding'/, 'redraw keeps the hold feedback');
// A save queued before sign-out is never sent with the next user's key: the credential is captured when the toggle happens.
const plainFetch = globalThis.fetch, putAuth = [];
globalThis.fetch = (path, options = {}) => { if (options.method === 'PUT') putAuth.push(options.headers?.Authorization); return plainFetch(path, options); };
await restore('chat-1');
toggle('charts', true);
toggle('budget-notes', false);
await tick();
assert.equal(putAuth.length, 1, 'the first save of user one is in flight');
api.disconnect();
await api.connect('test-secret-two');
while (putReleases.length) { putReleases.shift()(); await tick(); }
await tick();
assert.deepEqual(putAuth, ['Bearer test-secret'], 'a save queued before sign-out is refused, not sent with the next key');
globalThis.fetch = plainFetch;
// Rows keep their identity under toggles: only a changed guide list rebuilds them (the focused checkbox survives a toggle).
assert.equal(rowsKey([{ name: 'a', on: true, description: 'd' }]), rowsKey([{ name: 'a', on: false, description: 'd' }]), 'a toggle keeps the rows');
assert.notEqual(rowsKey([{ name: 'a', on: true }]), rowsKey([{ name: 'a', on: true }, { name: 'b', on: false }]), 'a new guide rebuilds the rows');
// An empty node catalog reads as 'No skills yet', not '0 of 0 on', and the sheet says why it is empty.
listed = []; await refresh(true);
assert.equal(summary(), 'No skills yet', 'an empty catalog has no count');
assert.match(sheetMarkup(), /This node has no skills yet\. Skills appear here when they are added or created\./, 'the sheet explains the empty catalog');
// Review: a refused save is shown and the picker returns to what the node stored.
{ const { problem } = await import('../web/skill-selection.js');
  listed = catalog; await refresh(true); await restore('chat-1');
  const before = globalThis.fetch;
  globalThis.fetch = (path, options = {}) => options.method === 'PUT'
    ? Promise.resolve({ ok: false, status: 500, json: async () => ({ message: 'node busy' }), headers: { get: () => null } }) : before(path, options);
  toggle('charts', true); await tick(); await tick(); await tick();
  assert.match(problem(), /Could not save the skills for this chat: node busy/, 'the failure is surfaced');
  assert.deepEqual(skillRequest(), ['code'], 'the selection is re-synced with the node');
  globalThis.fetch = before; }
console.log('Skill selection checks passed: default and saved selections, All/None, sheet markup and Skills page link');

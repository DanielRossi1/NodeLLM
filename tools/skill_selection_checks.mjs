// Composer skill selection: the default and the saved per-chat rule, the All/None rule and the sheet markup that opens the Skills page.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

globalThis.document = { querySelector: () => null, createElement: () => ({}) };
globalThis.window = { addEventListener() {}, removeEventListener() {} };
const { selectionOf, bulkSelection, refresh, restore, toggle, request: skillRequest } = await import('../web/skill-selection.js');
const { markup: sheetMarkup } = await import('../web/skill-sheet.js');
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
globalThis.fetch = (path, options = {}) => {
  const reply = data => Promise.resolve({ ok: true, status: 200, json: async () => data, headers: { get: () => null } });
  if (path === '/api/session') return reply({});
  if (path === '/api/skills') return reply({ skills: catalog });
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
console.log('Skill selection checks passed: default and saved selections, All/None, sheet markup and Skills page link');

// Composer skill selection: the default and the saved per-chat rule, the All/None rule and the sheet markup that opens the Skills page.
import assert from 'node:assert/strict';

globalThis.document = { querySelector: () => null, createElement: () => ({}) };
globalThis.window = { addEventListener() {}, removeEventListener() {} };
const { selectionOf, bulkSelection } = await import('../web/skill-selection.js');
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
console.log('Skill selection checks passed: default and saved selections, All/None, sheet markup and Skills page link');

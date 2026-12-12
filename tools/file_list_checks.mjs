// File list DOM: folder collapse, row menu, inline rename or move, folder moves and confirmed deletes update the list.
import assert from 'node:assert/strict';
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.dataset = {}; this.attrs = {}; this.listeners = {}; this.value = ''; this.ownText = ''; this.parent = null; }
  set textContent(value) { this.ownText = String(value); this.children = []; } get textContent() { return this.ownText + this.children.map(child => child.textContent).join(''); }
  set id(value) { this.attrs.id = value; } get id() { return this.attrs.id; }
  set className(value) { this.attrs.class = String(value); } get className() { return this.attrs.class || ''; }
  append(...nodes) { for (const node of nodes) { const child = typeof node === 'string' ? Object.assign(new Node('#text'), { ownText: node }) : node; child.parent = this; this.children.push(child); } }
  replaceChildren(...nodes) { this.children = []; this.append(...nodes); }
  setAttribute(key, value) { this.attrs[key] = String(value); } getAttribute(key) { return this.attrs[key]; }
  focus() { document.activeElement = this; }
  addEventListener(type, fn) { this.listeners[type] = fn; }
  showModal() { this.open = true; }
  close(value) { this.open = false; this.returnValue = value; this.listeners.close?.(); }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
  querySelectorAll(selector) { return this.all().filter(node => (selector.startsWith('.') ? node.className.split(' ').includes(selector.slice(1)) : node.tag === selector)); }
}
const body = new Node('body');
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => Object.assign(new Node('#text'), { ownText: String(text) }), body, activeElement: null };
const confirms = [];
globalThis.window = { confirm: message => { confirms.push(message); return confirmAnswer; } };
let confirmAnswer = true;
const { render } = await import('../web/work-files.js');
const buttons = node => node.all().filter(child => child.tag === 'button');
const named = (node, label) => buttons(node).find(child => child.textContent === label);
const cardPaths = panel => panel.querySelectorAll('.file-card').map(card => card.dataset.projectPath);
const settle = () => new Promise(done => setTimeout(done, 0));

const calls = [];
const actions = {
  open: path => calls.push(['open', path]), create: () => {},
  move: async (from, to) => { calls.push(['move', from, to]); return { path: to, version: 2 }; },
  moveFolder: async (from, to) => { calls.push(['moveFolder', from, to]); return { moved: [{ from: `${from}/a.py`, path: `${to}/a.py`, version: 1 }], failed: null }; },
  remove: async path => { calls.push(['remove', path]); return path; },
  removeFolder: async folder => { calls.push(['removeFolder', folder]); return { removed: [`${folder}/a.py`], failed: null }; },
};
const panel = new Node('section');
render(panel, [{ path: 'src/a.py', bytes: 10, version: 1 }, { path: 'README.md', bytes: 4, version: 1 }], actions);
assert.deepEqual(cardPaths(panel), ['src/a.py', 'README.md']);
const folderButton = panel.querySelectorAll('.file-folder')[0];
assert.equal(folderButton.attrs['aria-expanded'], 'true');
folderButton.onclick();
assert.equal(panel.querySelectorAll('.file-folder')[0].attrs['aria-expanded'], 'false', 'a folder row reports its state');
assert.deepEqual(cardPaths(panel), ['README.md'], 'collapsed folders hide their files');
panel.querySelectorAll('.file-folder')[0].onclick();assert.deepEqual(cardPaths(panel), ['src/a.py', 'README.md']);

// Rename or move a file: the inline form replaces the row and the list shows the new path afterwards.
const fileRow = panel.querySelectorAll('.file-row').find(row => row.querySelector('.file-card')?.dataset.projectPath === 'README.md');
assert.ok(named(fileRow, 'Rename or move'), 'the row menu offers rename and move');
named(fileRow, 'Rename or move').onclick();
const form = fileRow.querySelector('form'), input = fileRow.querySelector('input');
assert.equal(input.value, 'README.md');
input.value = ' docs/README.md/ ';
await form.onsubmit({ preventDefault() {} });
await settle();
assert.deepEqual(calls.at(-1), ['move', 'README.md', 'docs/README.md'], 'the trailing slash and spaces are removed');
assert.deepEqual(cardPaths(panel), ['docs/README.md', 'src/a.py'], 'the list follows the moved record; folders sort first');
assert.ok(panel.textContent.includes('Moved to docs/README.md'));

// Folder move: every file under the folder is updated from the reply.
const folderRow = panel.querySelectorAll('.file-row').find(row => row.querySelector('.file-folder')?.textContent.includes('src'));
assert.ok(folderRow.all().some(node => node.tag === 'details'), 'folder rows have a menu too');
named(folderRow, 'Rename or move').onclick();
const folderInput = folderRow.querySelector('input');assert.equal(folderInput.value, 'src');
folderInput.value = 'lib';await folderRow.querySelector('form').onsubmit({ preventDefault() {} });await settle();
assert.deepEqual(calls.at(-1), ['moveFolder', 'src', 'lib']);
assert.deepEqual(cardPaths(panel), ['docs/README.md', 'lib/a.py']);

// Delete asks first; cancelling keeps the file; confirming removes it from the list.
const current = panel.querySelectorAll('.file-row').find(row => row.querySelector('.file-card')?.dataset.projectPath === 'docs/README.md');
const confirmButton = index => body.children.find(node => node.tag === 'dialog').children[2].children[index];
let deleting = named(current, 'Delete').onclick(); confirmButton(0).onclick(); await deleting; await settle();
assert.equal(calls.some(call => call[0] === 'remove'), false, 'a declined delete does nothing');
deleting = named(current, 'Delete').onclick(); confirmButton(1).onclick(); await deleting; await settle();
assert.deepEqual(calls.at(-1), ['remove', 'docs/README.md']);
assert.deepEqual(cardPaths(panel), ['lib/a.py'], 'the deleted file leaves the list');
assert.equal(body.children.find(node => node.tag === 'dialog').children[1].textContent, 'Delete docs/README.md?');

// A failed step keeps the list and says why.
actions.move = async () => { throw Error('A file already exists at lib/a.py'); };
const again = new Node('section');render(again, [{ path: 'a.py', bytes: 1, version: 1 }], actions);
const row = again.querySelectorAll('.file-row')[0];named(row, 'Rename or move').onclick();
row.querySelector('input').value = 'b.py';await row.querySelector('form').onsubmit({ preventDefault() {} });await settle();
assert.ok(again.textContent.includes('A file already exists at lib/a.py'));
assert.deepEqual(cardPaths(again), ['a.py'], 'nothing changes after a refused move');

// Without move or remove actions, the rows offer no changes at all.
const readOnly = new Node('section');render(readOnly, [{ path: 'a.py', bytes: 1, version: 1 }], { open() {}, create() {} });
assert.equal(readOnly.querySelectorAll('.file-row-menu').length, 0);
assert.ok(!readOnly.textContent.includes('Rename or move'));
console.log('File list checks passed: folder collapse, row menu, rename or move for files and folders, confirmed delete, refused moves and read-only lists');

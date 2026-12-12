// Deleted files section: lists paths without a current file, restores the newest kept text, opens and leaves the history.
import assert from 'node:assert/strict';
class Node {
  constructor(tag) { Object.assign(this, { tag, children: [], attrs: {}, ownText: '', className: '', type: '', disabled: false, onclick: null }); }
  set textContent(value) { this.ownText = String(value); this.children = []; }
  get textContent() { return this.ownText + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(key, value) { this.attrs[key] = String(value); }
  getAttribute(key) { return this.attrs[key]; }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
  click() { return this.onclick?.(); }
  addEventListener(type, fn) { (this._listeners ??= {})[type] = fn; }
  showModal() { this.open = true; }
  close(value) { this.open = false; this.returnValue = value; this._listeners?.close?.(); }
}
const body = new Node('body');
globalThis.document = { createElement: tag => new Node(tag), body };
let confirmAnswer = true;
const confirms = [];
globalThis.window = { confirm: message => { confirms.push(message); return confirmAnswer; } };
const { deletedSection, listDeleted } = await import('../web/deleted-files.js');
const tick = () => new Promise(done => setTimeout(done, 0));
const httpError = (status, message = 'HTTP error') => Object.assign(new Error(message), { status });
const base = '/api/projects/p1/files';
const entry = { path: 'notes/a.md', version: 2, sha256: 'x', bytes: 6, at: 1700000000, author: 'user' };

// Fetch stub: every request is recorded; routes answer by path with query, a function gets the options.
function fakeClient(routes) {
  const calls = [];
  const client = async (path, options = {}) => {
    calls.push({ path, method: options.method || 'GET', body: options.body ? JSON.parse(options.body) : null });
    const route = routes[path];
    if (route instanceof Error) throw route;
    if (route === undefined) throw httpError(404, 'Not found');
    return typeof route === 'function' ? route(options) : route;
  };
  return { client, calls };
}
const buttons = node => node.all().filter(child => child.tag === 'button');
const named = (node, label) => buttons(node).find(child => child.textContent === label);
const rows = node => node.all().filter(child => child.className === 'file-history-row');
const dialogButton = index => body.all().find(node => node.tag === 'dialog').children[2].children[index];
const dialogText = () => body.all().find(node => node.tag === 'dialog').children[1].textContent;

// List: one row per deleted path, labelled buttons, and an explicit empty state.
let { client, calls } = fakeClient({ [`${base}/deleted`]: { files: [entry] } });
let changes = 0, notes = [];
let section = deletedSection({ client, projectId: 'p1', notify: m => notes.push(m), changed: () => changes++ });
await tick();
assert.equal(section.attrs.class, undefined, 'the section is plain markup');
assert.equal(rows(section).length, 1, 'one row per deleted path');
assert.ok(section.textContent.includes('notes/a.md') && section.textContent.includes('Last text: version 2'));
assert.equal(named(section, 'Restore').attrs['aria-label'], 'Restore notes/a.md', 'buttons say which file they act on');
assert.equal(named(section, 'View history').attrs['aria-label'], 'View history of notes/a.md');
assert.deepEqual(await listDeleted(client, 'p1'), [entry]);
({ client } = fakeClient({ [`${base}/deleted`]: { files: [] } }));
section = deletedSection({ client, projectId: 'p1' });
await tick();
assert.ok(section.textContent.includes('No deleted files are kept in the history.'), 'an empty list says so');
({ client } = fakeClient({ [`${base}/deleted`]: httpError(404) }));
section = deletedSection({ client, projectId: 'p1' });
await tick();
assert.ok(section.textContent.includes('Deleted files are not available on this node yet.'), 'an older node is reported, not as a failure');

// Restore: asks first; a confirmed restore posts the newest kept version and reloads the Files view.
({ client, calls } = fakeClient({
  [`${base}/deleted`]: { files: [entry] },
  [`${base}/restore`]: () => ({ version: 3 }),
}));
changes = 0; notes = [];
section = deletedSection({ client, projectId: 'p1', notify: m => notes.push(m), changed: () => changes++ });
await tick();
let restoring = named(section, 'Restore').click(); dialogButton(0).onclick(); await restoring; await tick();
assert.equal(calls.some(call => call.path.endsWith('/restore')), false, 'declining the confirmation restores nothing');
restoring = named(section, 'Restore').click(); dialogButton(1).onclick(); await restoring; await tick();
assert.deepEqual(calls.at(-1), { path: `${base}/restore`, method: 'POST', body: { path: 'notes/a.md', version: 2 } });
assert.equal(changes, 1, 'the Files view is reloaded once');
assert.deepEqual(notes, ['notes/a.md restored']);
assert.ok(dialogText().includes('Restore notes/a.md'), 'the confirmation names the file');

// Restore failure: the message is shown and the button works again.
({ client } = fakeClient({ [`${base}/deleted`]: { files: [entry] }, [`${base}/restore`]: httpError(409, 'The file changed.') }));
section = deletedSection({ client, projectId: 'p1' });
await tick();
const failingRestore = named(section, 'Restore').click(); dialogButton(1).onclick(); await failingRestore; await tick();
assert.ok(section.textContent.includes('The file changed.'));
assert.equal(named(section, 'Restore').disabled, false, 'a failed restore can be tried again');

// View history: the history panel opens for the path, and Back returns to the deleted list.
({ client, calls } = fakeClient({
  [`${base}/deleted`]: { files: [entry] },
  [`${base}/history?path=notes%2Fa.md`]: { versions: [{ version: 2, at: 1700000000, bytes: 6, author: 'user' }, { version: 1, at: 1699990000, bytes: 3, author: 'user' }] },
}));
section = deletedSection({ client, projectId: 'p1' });
await tick();
await named(section, 'View history').click(); await tick();
assert.ok(section.textContent.includes('Version history') && section.textContent.includes('Version 2') && section.textContent.includes('Version 1'));
assert.equal(named(section, 'Restore'), undefined, 'the deleted list is replaced while the history is open');
await named(section, 'Back').click(); await tick();
assert.ok(section.textContent.includes('Deleted files') && rows(section).length === 1, 'Back returns to the deleted list');
console.log('Deleted files checks passed: list of paths without a current file, labelled Restore and View history, confirmed restore of the newest kept version, older nodes and failures reported, history and Back');
process.exit(0);

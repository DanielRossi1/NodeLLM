import assert from 'node:assert/strict';
import {holdable} from '../web/history-hold.js';
// Fake timers: the hold fires only when the test says so, so tap, move and scroll cases are deterministic.
let pendingTimer = null;
const delays = [], originalSet = globalThis.setTimeout, originalClear = globalThis.clearTimeout;
globalThis.setTimeout = (fn, ms) => { delays.push(ms); pendingTimer = fn; return 7; };
globalThis.clearTimeout = () => { pendingTimer = null; };
const fire = () => { const fn = pendingTimer; pendingTimer = null; fn?.(); };
const event = fields => ({ clientX: 10, clientY: 20, pointerType: 'touch', preventDefault() { this.prevented = true; }, ...fields });
let opened = 0;
const button = { isConnected: true }, held = holdable(button, () => opened++);
button.onpointerdown(event()); fire(); assert.equal(opened, 1); assert.deepEqual(delays, [500]);
assert.equal(held(), true, 'the hold is reported once');
assert.equal(held(), false, 'the report is consumed');
button.onpointerdown(event()); button.onpointerup(event()); fire(); assert.equal(opened, 1, 'a short tap never opens the menu');
button.onpointerdown(event()); button.onpointermove(event({ clientX: 19 })); fire(); assert.equal(opened, 1, 'a drag over 8 px cancels');
button.onpointerdown(event()); button.onpointermove(event({ clientX: 14, clientY: 23 })); fire(); assert.equal(opened, 2, 'small jitter keeps the hold');
button.onpointerdown(event()); button.onpointercancel(event()); fire(); assert.equal(opened, 2, 'a cancelled touch (scrolling) never opens the menu');
button.onpointerdown(event()); button.onpointerleave(event()); fire(); assert.equal(opened, 2);
const right = event(); button.oncontextmenu(right); assert.ok(right.prevented); assert.equal(opened, 3);
const key = event({ key: 'F10', shiftKey: true }); button.onkeydown(key); assert.ok(key.prevented); assert.equal(opened, 4);
const plain = event({ key: 'a' }); button.onkeydown(plain); assert.equal(plain.prevented, undefined); assert.equal(opened, 4);
globalThis.setTimeout = originalSet; globalThis.clearTimeout = originalClear;
console.log('Hold checks passed: 500 ms long press, tap/drag/scroll cancellation, click suppression, right click and menu keys');

// Work drawer: project rows hand long press to the shared menu; the menu lists the same actions as the project bar.
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.dataset = {}; this.attrs = {}; this.isConnected = true; this.textContent = ''; }
  replaceChildren(...items) { this.children = [...items]; }
  append(...items) { this.children.push(...items); }
  setAttribute(key, value) { this.attrs[key] = value; }
  after(...items) { this.siblings = items; }
  focus() { this.focused = true; }
  remove() { this.removed = true; }
  contains() { return false; }
  getBoundingClientRect() { return { left: 0, top: 0, right: 40, bottom: 40, width: 40, height: 40 }; }
  get offsetWidth() { return 120; } get offsetHeight() { return 100; }
  get style() { return this._style ||= {}; }
  get classList() { return { add() {}, remove() {}, toggle() {} }; }
  addEventListener(type, fn) { (this._listeners ??= {})[type] = fn; }
  showModal() { this.open = true; }
  close(value) { this.open = false; this.returnValue = value; this._listeners?.close?.(); }
}
const dispatched = [], calls = [];
globalThis.document = { createElement: tag => new Node(tag), querySelector: () => new Node('stub'), querySelectorAll: () => [], body: new Node('body'), addEventListener() {}, removeEventListener() {} };
Object.assign(globalThis, { addEventListener() {}, removeEventListener() {}, innerWidth: 390, innerHeight: 800 });
globalThis.window = { addEventListener() {}, dispatchEvent: event => dispatched.push(event.type) };
globalThis.fetch = async (path, options) => {
  calls.push([path, options?.method || 'GET']);
  const body = path === '/api/session' ? {} : path === '/api/projects' ? { projects: [{ id: 'p1', title: 'Alpha' }, { id: 'p2', title: 'Beta' }] } : {};
  return new Response(JSON.stringify(body));
};
const api = await import('../web/api.js'), context = await import('../web/work-context.js'), work = await import('../web/work-ui.js');
await api.connect('anna');
context.select('work', 'p1');
const menus = [], closed = [], root = new Node('div');
const count = await work.drawer(root, '', () => closed.push(true), { menu: (button, project) => menus.push([button, project.id]) });
assert.equal(count, 2);
const [first] = root.children;
assert.equal(first.dataset.projectId, 'p1'); assert.equal(first.attrs['aria-haspopup'], 'menu');
// Long press through the same holdable binding, with fake timers.
const scheduled = []; globalThis.setTimeout = fn => { scheduled.push(fn); return 1; };
first.onpointerdown(event({ pointerType: 'mouse' })); scheduled.shift()(); globalThis.setTimeout = originalSet;
assert.deepEqual(menus.map(([, id]) => id), ['p1'], 'long press asks for the project menu');
assert.equal(menus[0][0], first);
await first.onclick(); assert.equal(closed.length, 0, 'the held row click does not open the project');
assert.deepEqual(work.projectActions({ id: 'p2', title: 'Beta' }).map(([label]) => label), ['Rename', 'Export ZIP', 'Delete project']);
// Deleting a project that is not open: confirm gates the request and the open selection stays put.
const remove = work.projectActions({ id: 'p2', title: 'Beta' })[2][1];
const confirmButton = index => document.body.children.find(node => node.tag === 'dialog').children[2].children[index];
let pending = remove(); confirmButton(0).onclick(); await pending; assert.equal(calls.filter(([, m]) => m === 'DELETE').length, 0, 'cancelled confirm deletes nothing');
pending = remove(); confirmButton(1).onclick(); await pending;
assert.deepEqual(calls.filter(([, m]) => m === 'DELETE').map(([p]) => p), ['/api/projects/p2']);
assert.ok(dispatched.includes('nodellm:history'), 'deleting another project refreshes an open drawer');
assert.equal(context.state().project, 'p1', 'the open project is unaffected');
console.log('Work drawer hold checks passed: project rows open the shared menu, held rows do not open projects, cancelled and confirmed deletes');

// Main Work landing list: the same long press opens the shared project menu, a held row does not open the project,
// and the popover offers the project bar's actions and closes on Escape.
const layout = await import('../web/work-layout.js'), { openProjectMenu } = await import('../web/project-menu.js');
const landing = new Node('div'), landingMenus = [], chosen = [];
layout.landing(landing, [{ id: 'p1', title: 'Alpha' }], () => {}, id => chosen.push(id), () => {}, (anchor, project) => landingMenus.push([anchor, project.id]));
const every = node => [node, ...node.children.flatMap(every)];
const landingRow = every(landing).find(node => node.dataset?.projectId === 'p1');
assert.ok(landingRow, 'the landing list renders the project row');
const timers = []; globalThis.setTimeout = fn => { timers.push(fn); return 1; };
landingRow.onpointerdown(event({ pointerType: 'mouse' })); timers.shift()(); globalThis.setTimeout = originalSet;
assert.deepEqual(landingMenus.map(([, id]) => id), ['p1'], 'long press on the landing row asks for the project menu');
assert.equal(landingMenus[0][0], landingRow);
await landingRow.onclick(); assert.deepEqual(chosen, [], 'the held landing row does not open the project');
await landingRow.onclick(); assert.deepEqual(chosen, ['p1'], 'a plain click still opens the project');
const anchor = new Node('button'), notices = [];
openProjectMenu(anchor, work.projectActions({ id: 'p2', title: 'Beta' }), message => notices.push(message));
const popover = anchor.siblings[0];
assert.deepEqual(popover.children.map(option => option.textContent), ['Rename', 'Export ZIP', 'Delete project']);
assert.equal(popover.children[2].className, 'danger'); assert.equal(popover.focused, true);
popover.onkeydown({ key: 'Escape', preventDefault() {} });
assert.equal(popover.removed, true, 'Escape closes the popover'); assert.equal(anchor.focused, true, 'focus returns to the row');
console.log('Work landing hold checks passed: long press opens the shared project menu on the main list, held rows do not open projects, the popover closes on Escape');

// Regression (24 November, phone): deleting from the main list left the row on screen, and a retry failed with "Project or
// file unavailable". The delete came from the landing list, which only re-renders through navigate(); it now re-renders.
const navigations = [], deleteNotices = [];
work.install({ busy: () => false, reset: async () => true, discard: () => true, open: () => true, notify: message => deleteNotices.push(message),
  navigate: () => navigations.push('render') });
context.select('work', null);
const landingDelete = work.projectActions({ id: 'p2', title: 'Beta' })[2][1];
const before = calls.length;
const landingPending = landingDelete(); confirmButton(1).onclick(); await landingPending;
const landingDeletes = calls.slice(before).filter(([, m]) => m === 'DELETE');
assert.deepEqual(landingDeletes.map(([p]) => p), ['/api/projects/p2'], 'one DELETE with the row id');
assert.deepEqual(navigations, ['render'], 'the landing list is re-rendered after the delete');
// The same action through the long-press popover: one click, one DELETE, one re-render, no error notice.
const popoverAnchor = new Node('button'), mid = calls.length;
openProjectMenu(popoverAnchor, work.projectActions({ id: 'p2', title: 'Beta' }), message => deleteNotices.push(message));
const popoverClick = popoverAnchor.siblings[0].children[2].onclick(); confirmButton(1).onclick(); await popoverClick;
assert.deepEqual(calls.slice(mid).filter(([, m]) => m === 'DELETE').map(([p]) => p), ['/api/projects/p2'], 'popover delete calls the API once');
assert.deepEqual(navigations, ['render', 'render'], 'popover delete re-renders the landing list');
assert.deepEqual(deleteNotices, [], 'a successful delete shows no error');
console.log('Work landing delete checks passed: one DELETE per action with the row id, the landing list is re-rendered, no stale row or error');

import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import { bind as bindStatus } from '../web/status-page.js';

// Regression: a poll with unchanged data must keep the existing elements (taps, focus and open cards survive).
class Node {
  constructor(tag) { this.tag = tag; this.children = []; this.textContent = ''; this.dataset = {}; this.className = ''; this.parent = null; }
  append(...nodes) { for (const node of nodes) { node.parent = this; this.children.push(node); } }
  replaceChildren(...nodes) { this.children = []; this.append(...nodes); }
  insertBefore(node, before) { this.children = this.children.filter(child => child !== node); const at = before ? this.children.indexOf(before) : this.children.length; node.parent = this; this.children.splice(at, 0, node); }
  remove() { this.parent.children = this.parent.children.filter(child => child !== this); }
  get firstChild() { return this.children[0]; } get lastChild() { return this.children.at(-1); }
}
const fields = new Map();
const field = selector => { if (!fields.has(selector)) fields.set(selector, new Node('div')); return fields.get(selector); };
const tabs = ['resources', 'queue'].map(value => ({ dataset: { statusTab: value }, setAttribute() {} }));
globalThis.document = { querySelector: field, querySelectorAll: () => tabs, createElement: tag => new Node(tag), hidden: false };
const timers = []; globalThis.setTimeout = fn => timers.push(fn); globalThis.clearTimeout = () => {};
const tick = () => new Promise(resolve => setImmediate(resolve));
let jobs = [];
globalThis.fetch = async path => path === '/api/session' ? new Response('{}') : new Response(JSON.stringify(path === '/api/admin/queue' ? { jobs } : {}));
await api.connect('fixture');
const job = (id, extra = {}) => ({ id, userId: 'u', clientId: 'c', endpoint: '/v1/chat', priority: 'NORMAL', state: 'RUNNING', elapsedMs: 1000, messageCount: 1, ...extra });
const poll = async () => { timers.pop()(); await tick(); await tick(); };

const close = bindStatus(); tabs[1].onclick(); await tick(); await tick();
jobs = [job('a'), job('b')]; await poll();
const list = field('#queue-list');
const [cardA, cardB] = list.children;
const cancelA = cardA.lastChild.lastChild;
assert.equal(cancelA.textContent, 'Cancel');
jobs = [job('a', { elapsedMs: 5000 }), job('b', { elapsedMs: 4000 })]; await poll();
assert.equal(list.children[0], cardA, 'unchanged job keeps its card');
assert.equal(cardA.lastChild.lastChild, cancelA, 'the Cancel button survives a poll');
assert.equal(cardA.lastChild.children.find(row => row.children[0].textContent === 'Elapsed').children[1].textContent, '5 s', 'elapsed time still updates');
jobs = [job('a', { state: 'COMPLETED', elapsedMs: 6000 }), job('b')]; await poll();
assert.equal(list.children[0], cardA, 'a changed job keeps its card element');
assert.equal(cardA.lastChild.children.find(row => row.children[0].textContent === 'Duration').children[1].textContent, '6 s', 'a finished job shows its fixed duration');
assert.notEqual(cardA.lastChild.lastChild, cancelA, 'a changed job rebuilds its details');
assert.equal(list.children[1], cardB); assert.equal(cardB.lastChild.lastChild.textContent, 'Cancel');
jobs = [job('b')]; await poll();
assert.deepEqual(list.children, [cardB], 'finished jobs are removed');
close(); api.disconnect();

// The admin key list repaints only when its data changed.
import { readFileSync } from 'node:fs';
const admin = readFileSync(new URL('../web/admin-state.js', import.meta.url), 'utf8');
assert.match(admin, /if \(next !== stamp\) \{ stamp = next; paint\(\); \}/, 'admin keys list repaints only when the JSON stamp changes');
console.log('Poll repaint checks passed: queue cards and key list keep elements while data is unchanged');

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// Minimal DOM: a <dialog> keeps returnValue across openings, like the browser, and close() without a value leaves it unchanged.
const make = tag => ({ tag, children: [], listeners: {}, hidden: false, textContent: '', className: '', open: false, returnValue: '', isConnected: true, parentElement: null,
  append(...nodes) { this.children.push(...nodes); }, setAttribute() {}, focus() {},
  addEventListener(name, fn) { this.listeners[name] = fn; },
  showModal() { this.open = true; },
  close(value) { if (value !== undefined) this.returnValue = value; this.open = false; this.listeners.close?.(); } });
globalThis.document = { body: make('body'), createElement: make };
const { confirmAction } = await import('../web/confirm-dialog.js');
const ask = () => { const promise = confirmAction({ title: 'Delete?' }); return promise; };

let promise = ask();
const box = document.body.children[0]; const [, , actions] = box.children; const [cancel, ok] = actions.children;
assert.equal(box.open, true);
ok.onclick();
assert.equal(await promise, true, 'the confirm button confirms');
assert.equal(box.returnValue, 'confirm');

// Regression: Escape / Android Back close the dialog without a value; the previous 'confirm' must not resolve as true.
promise = ask(); assert.equal(box.returnValue, '', 'returnValue is reset before every opening');
box.close();
assert.equal(await promise, false, 'closing without a button is a cancel');
promise = ask(); cancel.onclick(); assert.equal(await promise, false);
// A stale returnValue forced from outside is still not a confirmation unless the confirm button was pressed.
promise = ask(); box.returnValue = 'confirm'; box.close(); assert.equal(await promise, false, 'only the confirm button confirms');

// The archive "forget" dialog in the admin page uses the same rule.
assert.match(readFileSync(new URL('../web/admin-state.js', import.meta.url), 'utf8'), /dialog\.returnValue = '';[^\n]*\n\s*openDialog\(dialog\)/, 'forget dialog resets returnValue before opening');
console.log('Confirm dialog checks passed');

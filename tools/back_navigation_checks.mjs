import assert from 'node:assert/strict';
import { backStep, install, register, surfaces } from '../web/back-navigation.js';

// Order: dialogs, then menus and drawer (Escape), then the page, and only the root Chat page reports "not handled".
const closed = { dialogOpen: false, composerMenu: false, historyMenu: false, historyDrawer: false, view: 'chat' };
assert.equal(backStep(closed), null, 'root Chat page leaves the app');
assert.equal(backStep({ ...closed, composerMenu: true }), 'escape', 'open + menu closes first');
assert.equal(backStep({ ...closed, historyDrawer: true, view: 'node' }), 'escape', 'drawer closes before navigation');
assert.equal(backStep({ ...closed, historyMenu: true }), 'escape');
assert.equal(backStep({ ...closed, dialogOpen: true, composerMenu: true }), 'dialog', 'dialogs are innermost');
assert.equal(backStep({ ...closed, view: 'profile' }), 'chat', 'other pages return to Chat');
assert.equal(backStep({ ...closed, view: 'admin', composerMenu: false }), 'chat');

// DOM adapter with minimal stand-ins: visibility comes from the element, never from cached state.
function element(extra = {}) { return { hidden: false, close() { this.closed = true; }, ...extra }; }
function document(elements, view) {
  const listeners = [];
  return {
    body: { dataset: { view } },
    querySelector: selector => elements[selector] ?? null,
    dispatchEvent: event => { listeners.forEach(listener => listener(event)); return true; },
    addEventListener: (type, listener) => listeners.push(listener),
  };
}
const found = surfaces(document({ '#composer-menu': element({ hidden: true }), '#history-drawer.open': element() }, 'chat'), 'chat');
assert.equal(found.composerMenu, false, 'hidden menu is not open');
assert.equal(found.historyDrawer, true);

const dialog = element();
const openDialogs = { 'dialog[open]:not(.user-question)': dialog };
const doc = document(openDialogs, 'chat');
const win = {};
let navigated = null;
const remove = install(view => { navigated = view; }, doc, win);
assert.equal(win.nodellmBack(), true); assert.equal(dialog.closed, true, 'dialog closed first');
openDialogs['dialog[open]:not(.user-question)'] = null; // a closed dialog is no longer [open] in the DOM
assert.equal(win.nodellmBack(), false, 'root Chat page is not handled');
const profile = document({}, 'profile');
const winProfile = {}; install(view => { navigated = view; }, profile, winProfile);
assert.equal(winProfile.nodellmBack(), true); assert.equal(navigated, 'chat', 'profile returns to Chat');
const menuDoc = document({ '#composer-menu': element() }, 'chat');
const winMenu = {}; install(() => {}, menuDoc, winMenu);
let menuEscapes = 0;
menuDoc.addEventListener('keydown', event => { if (event.key === 'Escape') menuEscapes++; });
assert.equal(winMenu.nodellmBack(), true);
assert.equal(menuEscapes, 1, 'an open menu receives one Escape');
remove(); assert.equal('nodellmBack' in win, false);

// Layers (file viewer, Work steps): newest first, a declining layer passes Back on, and dialogs stay innermost.
const calls = [];
const layerDoc = document({}, 'chat');
const layerWin = {};
install(() => { throw new Error('navigation is not expected while a layer closes'); }, layerDoc, layerWin);
const outer = register(() => { calls.push('outer'); return true; });
const inner = register(() => { calls.push('inner'); return false; });
assert.equal(layerWin.nodellmBack(), true); assert.deepEqual(calls, ['inner', 'outer'], 'newest declines, older layer closes');
calls.length = 0; outer();
assert.equal(layerWin.nodellmBack(), false, 'only a declining layer left: root Chat leaves the app');
assert.deepEqual(calls, ['inner']);
inner();
const profileDoc = document({}, 'profile');
const profileWin = {};
let profileNavigated = null;
install(view => { profileNavigated = view; }, profileDoc, profileWin);
const viewerLayer = register(() => { calls.push('viewer'); return true; });
calls.length = 0; assert.equal(profileWin.nodellmBack(), true); assert.deepEqual(calls, ['viewer'], 'an open layer closes before the page returns to Chat');
assert.equal(profileNavigated, null, 'page navigation waits for the layer');
viewerLayer();
const dialogLayerDoc = document({ 'dialog[open]:not(.user-question)': element() }, 'chat');
const dialogLayerWin = {}; install(() => {}, dialogLayerDoc, dialogLayerWin);
calls.length = 0; const dialogLayer = register(() => { calls.push('layer'); return true; });
assert.equal(dialogLayerWin.nodellmBack(), true); assert.deepEqual(calls, [], 'a dialog is closed before any layer');
dialogLayer();
console.log('Back navigation checks passed: dialogs, menus, drawer, page return, layers and root exit');

// Regression: Back must not close the inline user-question card (its close handler would skip the run); closing a modal passes 'cancel'.
{
  const selectors = []; let value = null;
  const inline = element(), modal = element({ close(result) { value = result; } });
  const page = { body: { dataset: { view: 'chat' } }, dispatchEvent() { return true; }, addEventListener() {},
    querySelector: selector => { selectors.push(selector); return selector === 'dialog[open]:not(.user-question)' ? null : selector === 'dialog[open]' ? inline : null; } };
  const w = {}; install(() => {}, page, w);
  assert.equal(w.nodellmBack(), false, 'only the user-question card is open: Back is not handled by it');
  assert.equal(inline.closed, undefined, 'user-question card untouched');
  const withModal = { ...page, querySelector: selector => selector === 'dialog[open]:not(.user-question)' ? modal : null };
  const w2 = {}; install(() => {}, withModal, w2);
  assert.equal(w2.nodellmBack(), true); assert.equal(value, 'cancel', 'Back closes a modal dialog as a cancel');
}

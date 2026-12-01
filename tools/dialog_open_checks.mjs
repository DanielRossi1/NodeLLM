import assert from 'node:assert/strict';
import { isRendered, openDialog } from '../web/dialog-open.js';
import { withDeadline } from '../web/deadline.js';

// Minimal element model: enough for openDialog (parentElement, hidden, style, isConnected, open, showModal, append).
const body = { parentElement: null, hidden: false, isConnected: true, children: [], append(node) { node.parentElement = body; node.isConnected = true; this.children.push(node); } };
globalThis.document = { body };
const element = (parentElement, props = {}) => ({ nodeType: 1, parentElement, hidden: false, style: {}, isConnected: true, open: false, ...props,
  showModal() { this.open = true; this.renderedAtShowModal = isRendered(this); this.parentAtShowModal = this.parentElement; } });
const dialogIn = parent => element(parent, { isDialog: true });

// Hidden ancestor (the forget-dialog bug): the dialog is moved to body before it becomes modal and is rendered there.
const section = element(body, { hidden: true });
const hiddenDialog = dialogIn(section);
openDialog(hiddenDialog);
assert.equal(hiddenDialog.parentAtShowModal, body, 'a dialog under a hidden container is moved to body first');
assert.equal(hiddenDialog.renderedAtShowModal, true);
assert.equal(hiddenDialog.open, true);

// display:none set inline on an ancestor counts as hidden too.
const collapsed = element(element(body, { style: { display: 'none' } }));
const collapsedDialog = dialogIn(collapsed);
openDialog(collapsedDialog);
assert.equal(collapsedDialog.parentAtShowModal, body);

// Computed display:none from a stylesheet is caught through getComputedStyle when the browser provides it.
const styled = element(body, { computed: 'none' });
globalThis.getComputedStyle = node => ({ display: node.computed ?? 'block' });
const styledDialog = dialogIn(styled);
openDialog(styledDialog);
assert.equal(styledDialog.parentAtShowModal, body);
delete globalThis.getComputedStyle;

// A dialog in a rendered container stays where it is.
const page = element(body);
const pageDialog = dialogIn(page);
openDialog(pageDialog);
assert.equal(pageDialog.parentAtShowModal, page, 'a rendered dialog is not moved');
assert.equal(isRendered(pageDialog), true);

// A detached dialog is attached to body before it is shown; an already open dialog is left alone.
const detached = dialogIn(null); detached.isConnected = false;
openDialog(detached);
assert.equal(detached.parentAtShowModal, body);
const alreadyOpen = dialogIn(page); alreadyOpen.open = true; alreadyOpen.showModal = () => assert.fail('an open dialog is not shown twice');
openDialog(alreadyOpen);

// withDeadline: a settled promise wins; a slow one is rejected with the readable message.
assert.equal(await withDeadline(Promise.resolve('done'), 50, 'late'), 'done');
await assert.rejects(withDeadline(new Promise(() => {}), 5, 'The node did not confirm in time.'), { message: 'The node did not confirm in time.' });
console.log('Dialog open checks passed: hidden, collapsed, computed, rendered, detached and open dialogs; request deadline.');

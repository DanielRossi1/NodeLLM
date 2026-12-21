// Android Back: the innermost open surface closes first, then the app returns to the Chat page. Only the root Chat page
// reports "not handled", so the activity moves to the background there instead of being destroyed.
const layers = [];
const MODAL = 'dialog[open]:not(.user-question)'; // the inline user-question card is not a surface Back may close
/** Pure decision: which step Back takes, given what is open. */
export function backStep({ dialogOpen, composerMenu, historyMenu, historyDrawer, view }) {
  if (dialogOpen) return 'dialog';
  if (composerMenu || historyMenu || historyDrawer) return 'escape';
  if (view !== 'chat') return 'chat';
  return null;
}
/** Reads the open surfaces of the page; each flag is a visible element, never a cached state. */
export function surfaces(doc, view) {
  const visible = selector => { const element = doc.querySelector(selector); return !!element && !element.hidden; };
  return { dialogOpen: !!doc.querySelector(MODAL), composerMenu: visible('#composer-menu'),
    historyMenu: visible('#history-menu'), historyDrawer: !!doc.querySelector('#history-drawer.open'), view };
}
/** Registers an open layer (file viewer, Work step). [close] returns true when it handled Back. Returns the removal. */
export function register(close) {
  const layer = { close };
  layers.push(layer);
  return () => { const at = layers.indexOf(layer); if (at >= 0) layers.splice(at, 1); };
}
/** Offers Back to the newest layer first; a layer that declines leaves the decision to the next one. */
function closeLayer() {
  for (let index = layers.length - 1; index >= 0; index--) if (layers[index].close()) return true;
  return false;
}
/** Publishes window.nodellmBack for the native activity; [navigate] renders a page by name. Returns the removal. */
export function install(navigate, doc = document, win = window) {
  win.nodellmBack = () => {
    const flags = surfaces(doc, doc.body.dataset.view);
    // Only modal dialogs are closed by Back; an inline card (user question) stays: closing it would skip the run.
    const modal = doc.querySelector(MODAL);
    if (modal) { modal.close('cancel'); return true; }
    if (closeLayer()) return true;
    const step = backStep({ ...flags, dialogOpen: false });
    if (step === 'escape') { doc.dispatchEvent(Object.assign(new Event('keydown', { bubbles: true, cancelable: true }), { key: 'Escape' })); return true; }
    if (step === 'chat') { navigate('chat'); return true; }
    return false;
  };
  return () => { delete win.nodellmBack; };
}

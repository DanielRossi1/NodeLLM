import { openDialog } from './dialog-open.js';

// The app-styled replacement for window.confirm: one reusable modal dialog, promise-based.
let dialog = null, titleEl = null, textEl = null, okEl = null, cancelEl = null, settle = null, ignoringClose = false, confirmed = false;
function ensure() {
  if (dialog) return dialog;
  dialog = document.createElement('dialog');
  dialog.setAttribute('aria-labelledby', 'app-confirm-title');
  titleEl = document.createElement('h3'); titleEl.id = 'app-confirm-title';
  textEl = document.createElement('p'); textEl.id = 'app-confirm-text';
  const actions = document.createElement('div'); actions.className = 'actions';
  cancelEl = document.createElement('button'); cancelEl.type = 'button'; cancelEl.className = 'secondary'; cancelEl.textContent = 'Cancel';
  okEl = document.createElement('button'); okEl.type = 'button'; okEl.className = 'danger'; okEl.id = 'app-confirm-ok';
  cancelEl.onclick = () => dialog.close('cancel');
  okEl.onclick = () => { confirmed = true; dialog.close('confirm'); };
  actions.append(cancelEl, okEl);
  dialog.append(titleEl, textEl, actions);
  dialog.addEventListener?.('close', () => { if (ignoringClose) { ignoringClose = false; return; } const done = settle; settle = null; const accepted = confirmed; confirmed = false; done?.(accepted); });
  document.body?.append(dialog);
  return dialog;
}

export function confirmAction({ title = 'Are you sure?', text = '', confirmLabel = 'Delete', danger = true } = {}) {
  return new Promise(resolve => {
    const current = ensure();
    if (settle) { const previous = settle; settle = null; previous(false); if (current.open) { ignoringClose = true; current.close('cancel'); } }
    settle = resolve;
    confirmed = false; current.returnValue = '';
    titleEl.textContent = title;
    textEl.textContent = text; textEl.hidden = !text;
    okEl.textContent = confirmLabel; okEl.className = danger ? 'danger' : 'primary';
    try { openDialog(current); }
    catch { settle = null; resolve(false); return; }
    cancelEl.focus?.();
  });
}

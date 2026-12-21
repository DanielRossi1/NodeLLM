// The way to open a <dialog>. Modal (the default) puts it in the top layer and makes the rest of the page inert.
// Inline (modal: false) keeps the page usable, for a card that waits beside the content.
// A dialog under a hidden or display:none ancestor is not rendered when opened, and a modal one would block every tap:
// such a dialog is moved to <body> first; the node is the same, so its listeners and form still work.
export function isRendered(element) {
  for (let node = element; node; node = node.parentElement) {
    if (node.hidden || node.style?.display === 'none') return false;
    if (node.nodeType === 1 && globalThis.getComputedStyle?.(node).display === 'none') return false;
  }
  return true;
}

export function openDialog(dialog, {modal = true} = {}) {
  if (dialog.open) return;
  // An inline card stays where the page put it (beside the composer); it is only attached when it has no place.
  if (!modal) {
    if (!dialog.isConnected) document.body.append(dialog);
    dialog.show();
    return;
  }
  if (!dialog.isConnected || !isRendered(dialog)) document.body.append(dialog);
  dialog.showModal();
}

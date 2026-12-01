// The only way to open a modal <dialog>. A dialog under a hidden or display:none ancestor enters the
// top layer without being rendered, and the rest of the page becomes inert: every tap is ignored.
// Such a dialog is moved to <body> first; the node is the same, so its listeners and form still work.
export function isRendered(element) {
  for (let node = element; node; node = node.parentElement) {
    if (node.hidden || node.style?.display === 'none') return false;
    if (node.nodeType === 1 && globalThis.getComputedStyle?.(node).display === 'none') return false;
  }
  return true;
}

export function openDialog(dialog) {
  if (dialog.open) return;
  if (!dialog.isConnected || !isRendered(dialog)) document.body.append(dialog);
  dialog.showModal();
}

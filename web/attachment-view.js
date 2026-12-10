import {thumb} from './attachment-image.js';
export const size = bytes => `${(bytes / 1024).toLocaleString('en', {maximumFractionDigits: 1})} KiB`;
const status = file => file.reason || ({UPLOADING: 'Loading…', PREPARING: 'Preparing…', READY: file.usable ? 'Ready' : 'Unusable', FAILED: 'Error'})[file.state];
/** The composer's draft row: a thumbnail for each prepared image, a status line and a remove button (text via textContent only). */
export function paint(root, files, remove) {
  root.replaceChildren(); root.hidden = !files.length;
  for (const file of files) {
    const row = document.createElement('div'), info = document.createElement('span'), button = document.createElement('button');
    row.className = file.state === 'FAILED' || (file.state === 'READY' && !file.usable) ? 'attachment-chip failed' : 'attachment-chip';
    if (file.kind === 'image' && file.state === 'READY' && file.id) row.append(thumb(file));
    info.textContent = `${file.name} · ${size(file.bytes)} · ${status(file)}`;
    button.type = 'button'; button.textContent = '×'; button.setAttribute('aria-label', `Remove ${file.name}`); button.onclick = () => remove(file);
    row.append(info, button); root.append(row);
  }
}
/** Attachments of a sent message: image thumbnails from the stored reference, chips for documents. */
export function render(root, message) {
  if (!message.attachments?.length && !message.attachmentNotes?.length) return;
  const list = document.createElement('div'); list.className = 'message-attachments';
  for (const file of message.attachments || []) {
    if (file.kind === 'image') { list.append(thumb(file, true)); continue; }
    const chip = document.createElement('span'); chip.textContent = `${file.name} · ${size(file.bytes)}`; list.append(chip);
  }
  for (const file of message.attachmentNotes || []) { const chip = document.createElement('span'); chip.textContent = `${file.name} · ${size(file.bytes)} · File not included in backup`; list.append(chip); }
  root.append(list);
}

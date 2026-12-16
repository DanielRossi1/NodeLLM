// Previews of prepared images: the node serves the owner's own prepared PNG by attachment ID (never a path or URL).
import * as api from './api.js';
const entries = new Map(); // id -> {promise, url}
const bytesOf = base64 => Uint8Array.from(atob(base64), character => character.charCodeAt(0));
function load(id, client) {
  let entry = entries.get(id);
  if (!entry) {
    entry = { url: null, promise: client(`/api/attachments/${encodeURIComponent(id)}/image`).then(view => {
      entry.url = URL.createObjectURL(new Blob([bytesOf(view.base64)], { type: 'image/png' })); return entry.url;
    }) };
    entry.promise.catch(() => { if (entries.get(id) === entry) entries.delete(id); });
    entries.set(id, entry);
  }
  return entry;
}
/** Sign-out or another key: every preview is revoked, including one still loading, so no image of the previous user stays addressable. */
api.onUserReset(() => { for (const entry of entries.values()) entry.promise.then(URL.revokeObjectURL, () => {}); entries.clear(); });
/** Drops a preview when its attachment is removed from the draft. */
export function forget(id) { const entry = entries.get(id); entries.delete(id); entry?.promise.then(URL.revokeObjectURL, () => {}); }
/** A thumbnail element for image [file]; text-only data goes in by textContent and alt, never as markup. */
export function thumb(file, large = false, client = api.sessionClient()) {
  const frame = document.createElement('span'), image = document.createElement('img');
  frame.className = large ? 'attachment-thumb large' : 'attachment-thumb'; image.alt = `Image ${file.name}`; image.decoding = 'async';
  const entry = load(file.id, client); frame.append(image);
  if (entry.url) image.src = entry.url;
  else entry.promise.then(url => { image.src = url; }, () => { frame.classList.add('missing'); frame.textContent = 'Image no longer available'; image.remove(); });
  return frame;
}
/** The owner's prepared PNG as a Blob, for saving or sharing a sent image. */
export async function imageBlob(id, client = api.sessionClient()) {
  const view = await client(`/api/attachments/${encodeURIComponent(id)}/image`);
  return new Blob([bytesOf(view.base64)], { type: view.mime || 'image/png' });
}

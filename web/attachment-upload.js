// Chunked attachment upload shared by the native app and LAN browsers. UI state belongs to the caller.
import * as native from './native.js';

const NATIVE_CHUNK = 45 * 1024; // 61440 base64 bytes, with room for JSON under 64 KiB
const pause = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));
const safeName = name => (name || 'allegato').replace(/[\u0000-\u001f/\\]/g, '_').slice(0, 128);

function base64(bytes) {
  let text = '';
  for (let index = 0; index < bytes.length; index += 0x8000) text += String.fromCharCode(...bytes.subarray(index, index + 0x8000));
  return btoa(text);
}
async function sha256(bytes) {
  if (!globalThis.crypto?.subtle) return null;
  return [...new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))].map(byte => byte.toString(16).padStart(2, '0')).join('');
}

/** Uploads [file] and waits for preparation; resolves with the final view (READY or FAILED). */
export async function upload(client, file, progress = () => {}, active = () => true) {
  const catalog = await client('/api/attachments');
  if (!active()) throw new Error('Upload cancelled.');
  if (!Number.isSafeInteger(file.size) || file.size<=0 || file.size>catalog.limits.fileBytes) throw new Error(`The file size must be between 1 byte and ${Math.floor(catalog.limits.fileBytes/1048576)} MiB.`);
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (!bytes.length) throw new Error('The file is empty.');
  const digest = await sha256(bytes);
  if (!active()) throw new Error('Upload cancelled.');
  const created = await client('/api/attachments', { method: 'POST', body: JSON.stringify({ name: safeName(file.name), bytes: bytes.length, ...(digest ? { sha256: digest } : {}) }) });
  try {
    const step = native.available() ? NATIVE_CHUNK : created.chunkBytes;
    if (!Number.isSafeInteger(step) || step <= 0) throw new Error('Invalid upload chunk size returned by the node.');
    for (let offset = 0; offset < bytes.length; offset += step) {
      if (!active()) throw new Error('Upload cancelled.');
      const chunk = bytes.subarray(offset, offset + step), path = `/api/attachments/${created.id}/content/${offset}`;
      if (native.available()) await client(path, { method: 'PUT', body: JSON.stringify({ base64: base64(chunk) }) });
      else await client(path, { method: 'PUT', body: chunk, headers: { 'Content-Type': 'application/octet-stream' } });
      progress({ id: created.id, state: 'UPLOADING', received: offset + chunk.length, bytes: bytes.length });
    }
    if (!active()) throw new Error('Upload cancelled.');
    let view = await client(`/api/attachments/${created.id}/complete`, { method: 'POST', body: '{}' });
    for (let attempt = 0; view.state === 'PREPARING' && attempt < 240 && active(); attempt++) {
      await pause(500); if (!active()) throw new Error('Upload cancelled.');
      view = await client(`/api/attachments/${created.id}`); if (active()) progress(view);
    }
    if (!active()) throw new Error('Upload cancelled.');
    if (view.state === 'PREPARING') throw new Error('Preparation did not finish within two minutes. Try a smaller document.');
    return view;
  } catch (error) {
    await client(`/api/attachments/${created.id}`, { method: 'DELETE' }).catch(() => {});
    throw error;
  }
}

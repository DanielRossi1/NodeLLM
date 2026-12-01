// Project archive: export a Work project as .zip and import a .zip as a new project. Chunks are base64 pieces of
// 30 KiB (a multiple of three bytes), so the encoded pieces concatenate exactly into the archive.
import { deliver } from './message-export.js';

export const CHUNK_BYTES = 30720;
export const MAX_ARCHIVE_BYTES = 4194304;
const MIME = 'application/zip';
const subtle = () => { if (!globalThis.crypto?.subtle) throw new Error('This browser cannot verify project archives.'); return crypto.subtle; };
const digest = async bytes => [...new Uint8Array(await subtle().digest('SHA-256', bytes))].map(value => value.toString(16).padStart(2, '0')).join('');
function base64(bytes) {
  let text = '';
  for (let index = 0; index < bytes.length; index += 0x8000) text += String.fromCharCode(...bytes.subarray(index, index + 0x8000));
  return btoa(text);
}
const titleFrom = name => (String(name || '').replace(/\.zip$/i, '').replace(/[\u0000-\u001f]/g, ' ').trim().slice(0, 100)) || 'Imported project';

/** Downloads the whole project as one archive; resolves with the save result ('saved', 'cancelled', 'downloaded', 'shared'). */
const RESULTS = { saved: name => `Saved ${name}.`, shared: () => 'Share sheet opened.', downloaded: name => `Download started: ${name}.`, cancelled: () => 'Export cancelled.' };
export async function exportProject(client, project, { save = (blob, name) => deliver(blob, name, false), notify = () => {} } = {}) {
  let session = null;
  try {
    notify('Preparing the project archive…');
    session = await client(`/api/projects/${project.id}/archive`);
    const parts = [];
    for (let offset = 0; ; ) {
      const chunk = await client(`/api/projects/archives/${session.id}/chunks/${offset}`);
      if (!Number.isSafeInteger(chunk.next) || chunk.next <= offset || typeof chunk.base64 !== 'string') throw new Error('Invalid project archive chunk.');
      parts.push(chunk.base64);
      offset = chunk.next;
      if (chunk.done) break;
    }
    const bytes = Uint8Array.from(atob(parts.join('')), character => character.charCodeAt(0));
    if (bytes.length !== session.bytes || await digest(bytes) !== session.sha256) throw new Error('Archive checksum mismatch. Export the project again.');
    notify(`Archive ready: ${session.fileName}.`);
    const result = await save(new Blob([bytes], { type: MIME }), session.fileName);
    notify((RESULTS[result] || (() => 'Export finished.'))(session.fileName));
    return result;
  } finally {
    if (session) await client(`/api/projects/archives/${session.id}`, { method: 'DELETE' }).catch(() => {});
  }
}

/** Uploads a .zip as a new project. Resolves with the created project; the upload session is always closed. */
export async function importProject(client, file, { progress = () => {}, active = () => true } = {}) {
  if (!file || !Number.isSafeInteger(file.size) || file.size <= 0 || file.size > MAX_ARCHIVE_BYTES) throw new Error('Project archives must be between 1 byte and 4 MiB.');
  const bytes = new Uint8Array(await file.arrayBuffer());
  const session = await client('/api/projects/imports', { method: 'POST', body: JSON.stringify({ title: titleFrom(file.name), bytes: bytes.length, sha256: await digest(bytes) }) });
  try {
    for (let offset = 0; offset < bytes.length; ) {
      if (!active()) throw new Error('Import cancelled.');
      const end = Math.min(bytes.length, offset + CHUNK_BYTES);
      const reply = await client(`/api/projects/imports/${session.id}/chunks`, { method: 'POST', body: JSON.stringify({ offset, base64: base64(bytes.subarray(offset, end)) }) });
      if (reply.next !== end) throw new Error('Import offset changed. Import the archive again.');
      offset = end;
      progress(`Uploading archive… ${Math.round(offset / bytes.length * 100)}%`);
    }
    progress('Checking and creating the project…');
    return await client(`/api/projects/imports/${session.id}/commit`, { method: 'POST', body: '{}' });
  } finally {
    await client(`/api/projects/imports/${session.id}`, { method: 'DELETE' }).catch(() => {});
  }
}

/** Landing-page control: a button that opens the system file picker and then opens the imported project. */
export function importControl(panel, { client, notify, imported }) {
  const input = document.createElement('input'), button = document.createElement('button');
  input.type = 'file'; input.accept = '.zip,application/zip'; input.hidden = true;
  button.type = 'button'; button.className = 'secondary'; button.textContent = 'Import ZIP';
  button.onclick = () => input.click();
  input.onchange = async () => {
    const file = input.files?.[0]; input.value = '';
    if (!file) return;
    button.disabled = true;
    try { const project = await importProject(client, file, { progress: notify }); await imported(project); }
    catch (error) { notify(error.message); }
    finally { button.disabled = false; }
  };
  panel.append(button, input);
}

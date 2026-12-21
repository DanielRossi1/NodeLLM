// Save or share what the model made. The chat keeps the live drawing; a file is built only when the user asks for one.
import * as native from './native.js';
import { pngBlob, vectorSvg } from './visual-export.js';
const safeName = title => (String(title || '').normalize('NFKD').replace(/[^\w\- ]+/g, '').trim().replace(/\s+/g, '-').slice(0, 60) || 'nodellm');

const base64 = async blob => {
  const bytes = new Uint8Array(await blob.arrayBuffer()); let text = '';
  for (let i = 0; i < bytes.length; i += 0x8000) text += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(text);
};
/** Phone: system document picker or Android share sheet. Browser: download, or the browser's share sheet when it accepts files. */
export async function deliver(blob, name, share) {
  if (native.available()) {
    const reply = await native.exportFile(share ? 'share' : 'save', name, blob.type, await base64(blob));
    const result = JSON.parse(reply.body); if (reply.status >= 400) throw Error(result.message);
    return share ? 'shared' : result.saved ? 'saved' : 'cancelled';
  }
  const file = new File([blob], name, { type: blob.type });
  if (share && navigator.canShare?.({ files: [file] })) {
    try { await navigator.share({ files: [file], title: name }); return 'shared'; }
    catch (error) { if (error?.name === 'AbortError') return 'cancelled'; throw error; }
  }
  const url = URL.createObjectURL(blob), anchor = document.createElement('a'); anchor.href = url; anchor.download = name; anchor.hidden = true;
  document.body.append(anchor); anchor.click(); anchor.remove(); setTimeout(() => URL.revokeObjectURL(url), 30000);
  return share ? 'downloaded' : 'saved';
}

const NOTES = { saved: 'Saved.', shared: 'Share sheet opened.', cancelled: 'Cancelled.', downloaded: 'This browser cannot share files: downloaded instead.' };
const KIND = { static: 'static picture', source: 'editable source' };

/** One menu per file. Each format says whether it is a static picture or the source text; the file is built on Save or Share. */
function exportMenu({ title, formats }) {
  const bar = document.createElement('div'); bar.className = 'export-actions';
  const choose = document.createElement('select'); choose.setAttribute('aria-label', 'Export format');
  const hint = document.createElement('span'); hint.className = 'small muted';
  const note = document.createElement('span'); note.className = 'small muted'; note.setAttribute('role', 'status');
  const describe = () => { const format = formats.find(item => item.id === choose.value); hint.textContent = format ? format.note : ''; };
  for (const format of formats) {
    const option = document.createElement('option'); option.value = format.id;
    option.textContent = `${format.label} · ${KIND[format.kind]}`; choose.append(option);
  }
  choose.onchange = describe;
  const controls = [choose];
  const run = async (share) => {
    const format = formats.find(item => item.id === choose.value); if (!format) return;
    controls.forEach(control => { control.disabled = true; }); note.textContent = share ? 'Preparing…' : 'Saving…';
    try { note.textContent = NOTES[await deliver(await format.build(), `${safeName(title)}.${format.extension}`, share)]; }
    catch (error) { note.textContent = error?.message || 'Could not export.'; }
    finally { controls.forEach(control => { control.disabled = false; }); }
  };
  const button = (label, share) => { const node = document.createElement('button'); node.type = 'button'; node.className = 'secondary'; node.textContent = label; node.onclick = () => run(share); controls.push(node); return node; };
  describe();
  bar.append(choose, button('Save', false), button('Share', true), hint, note);
  return bar;
}

/** Menu under a chart or diagram: PNG and SVG are static pictures; JSON is the definition the drawing was made from. */
export function visualMenu(figure, source) {
  const title = figure.querySelector('figcaption')?.textContent || (figure.classList.contains('diagram') ? 'diagram' : 'chart');
  return exportMenu({ title, formats: [
    { id: 'png', label: 'Image (PNG)', kind: 'static', extension: 'png', note: 'A picture at device resolution on the chart background. It does not change.', build: () => pngBlob(figure) },
    { id: 'svg', label: 'Vector (SVG)', kind: 'static', extension: 'svg', note: 'A scalable picture. Its text uses the system fonts.', build: async () => vectorSvg(figure) },
    { id: 'json', label: 'Source (JSON)', kind: 'source', extension: 'json', note: 'The text the drawing was made from. It is not a picture.', build: async () => new Blob([source], { type: 'application/json' }) },
  ] });
}

/** Menu under an HTML block: the page is saved as the source file, which runs only when opened. */
export function htmlMenu(preview, source) {
  return exportMenu({ title: 'page', formats: [
    { id: 'html', label: 'Source (HTML)', kind: 'source', extension: 'html', note: 'The page as a file. It runs only when a browser opens it.', build: async () => new Blob([source], { type: 'text/html' }) },
  ] });
}

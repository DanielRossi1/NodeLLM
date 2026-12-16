import {thumb, imageBlob} from './attachment-image.js';
import {deliver} from './message-export.js';
import {openDialog} from './dialog-open.js';
import {onUserReset} from './api.js';
const size = bytes => `${(bytes / 1024).toLocaleString('en', {maximumFractionDigits: 1})} KiB`;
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
let viewer = null, viewerImage = null, viewerNote = null, viewerBlob = null, viewerUrl = null, viewerFile = null, viewerRequest = 0;
/** Drops the open image and invalidates any load still in flight, so a late reply cannot show or save the wrong picture. */
function releaseViewer() { viewerRequest++; viewerBlob = null; viewerFile = null; if (viewerUrl) URL.revokeObjectURL(viewerUrl); viewerUrl = null; }
/** Sign-out or another key: an open picture of the previous user is closed and its blob revoked, so it cannot be saved or shared by the next user. */
onUserReset(() => { if (viewer?.open) viewer.close(); releaseViewer(); viewerImage?.removeAttribute?.('src'); });
/** Full-size view of a sent image with Save/Share, so generated and attached pictures stay reachable after the chat is reopened. */
function openViewer(file) {
  if (!viewer) {
    viewer = document.createElement('dialog'); viewer.className = 'image-viewer'; viewer.setAttribute('aria-label', 'Image preview');
    viewerImage = document.createElement('img');
    const actions = document.createElement('div'); actions.className = 'actions';
    const save = document.createElement('button'); save.type = 'button'; save.className = 'secondary'; save.textContent = 'Save image';
    const share = document.createElement('button'); share.type = 'button'; share.className = 'secondary'; share.textContent = 'Share';
    const close = document.createElement('button'); close.type = 'button'; close.className = 'secondary'; close.textContent = 'Close';
    viewerNote = document.createElement('p'); viewerNote.className = 'small muted'; viewerNote.setAttribute('role', 'status');
    const act = shareFlag => async () => {
      if (!viewerBlob) return;
      viewerNote.textContent = shareFlag ? 'Preparing share…' : 'Saving…';
      try { const result = await deliver(viewerBlob, viewerFile?.name || 'image.png', shareFlag); viewerNote.textContent = {saved: 'Saved.', cancelled: 'Cancelled.', shared: 'Share sheet opened.', downloaded: 'Downloaded instead.'}[result] || 'Done.'; }
      catch (error) { viewerNote.textContent = error.message || 'Could not export the image.'; }
    };
    save.onclick = act(false); share.onclick = act(true); close.onclick = () => viewer.close();
    actions.append(save, share, close);
    viewer.append(viewerImage, actions, viewerNote);
    viewer.addEventListener('close', releaseViewer);
    document.body.append(viewer);
  }
  viewerImage.alt = `Image ${file.name}`;
  viewerNote.textContent = 'Loading…'; releaseViewer(); viewerFile = file;
  const request = viewerRequest;
  imageBlob(file.id).then(blob => {
    if (request !== viewerRequest) return;
    viewerBlob = blob; viewerUrl = URL.createObjectURL(blob); viewerImage.src = viewerUrl; viewerNote.textContent = '';
  }, error => { if (request === viewerRequest) viewerNote.textContent = error.message || 'Image unavailable.'; });
  openDialog(viewer);
}
/** Attachments of a sent message: image thumbnails from the stored reference, chips for documents. */
export function render(root, message) {
  if (!message.attachments?.length && !message.attachmentNotes?.length) return;
  const list = document.createElement('div'); list.className = 'message-attachments';
  for (const file of message.attachments || []) {
    if (file.kind === 'image') { const frame = thumb(file, true); frame.onclick = () => openViewer(file); list.append(frame); continue; }
    const chip = document.createElement('span'); chip.textContent = `${file.name} · ${size(file.bytes)}`; list.append(chip);
  }
  for (const file of message.attachmentNotes || []) { const chip = document.createElement('span'); chip.textContent = `${file.name} · ${size(file.bytes)} · File not included in backup`; list.append(chip); }
  root.append(list);
}

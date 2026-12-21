import { bytes, element } from './model-library.js';

const labels = { DOWNLOADING: 'Downloading model', VERIFYING: 'Verifying SHA-256', PAUSING: 'Pausing download',
  PAUSED: 'Download paused', CANCELLING: 'Cancelling download', FAILED: 'Download failed', COMPLETED: 'Download verified' };
/** States in which the backend refuses a new download: in flight, paused, and also FAILED (the partial file must be resumed or cancelled first). */
export const blocksNewDownload = state => ['DOWNLOADING', 'VERIFYING', 'PAUSING', 'PAUSED', 'CANCELLING', 'FAILED'].includes(state);
// libraryModels() lists the node's local models: a verified download that is already listed collapses into its library row.
export function create(root, send, active = () => true, libraryModels = () => []) {
  const title = element('h3'), file = element('p'), progress = element('progress'), amount = element('p');
  const status = element('p', null, 'small muted'), error = element('p', null, 'error'), actions = element('div', null, 'page-actions');
  error.setAttribute('role', 'alert');
  root.className = 'download-progress'; root.setAttribute('aria-label', 'Model download');
  progress.setAttribute('aria-label', 'Model download progress'); status.setAttribute('role', 'status');
  let record, pending = false, failure = '', dismissedFile = null;
  const controls = {};
  for (const [label, operation] of [['Pause', 'pause'], ['Resume', 'resume'], ['Cancel', 'cancel']]) {
    const button = element('button', label, 'secondary'); button.type = 'button'; controls[operation] = button;
    button.onclick = async () => {
      if (pending || root.hidden || button.hidden || !active()) return;
      pending = true; failure = ''; paint();
      try { await send(`/api/admin/models/download/${operation}`); }
      catch (cause) { failure = cause.message || 'Download action failed. Refresh the page to check its state.'; }
      finally { pending = false; if (active()) paint(); }
    };
    actions.append(button);
  }
  const dismiss = element('button', 'Dismiss', 'secondary'); dismiss.type = 'button';
  dismiss.onclick = () => { dismissedFile = record?.fileName ?? null; paint(); };
  controls.dismiss = dismiss; actions.append(dismiss);
  root.replaceChildren(title, file, progress, amount, status, error, actions);
  // A verified download is finished once the library lists the same file (checksum and size) or the user dismissed it.
  // An outcome notice (a projector's association result) stays on the card until Dismiss, so it is never hidden by the library row.
  const collapsed = () => record?.state === 'COMPLETED' && (dismissedFile === record.fileName || (!record.notice && libraryModels().some(model =>
    model.sha256 === record.variant?.sha256 && model.bytes === record.variant?.bytes)));
  function paint() {
    root.hidden = !record || record.state === 'IDLE' || collapsed(); if (root.hidden) return;
    const total = Number(record.variant?.bytes), received = Math.max(0, Number(record.received) || 0);
    const known = Number.isFinite(total) && total > 0, value = known ? Math.min(received, total) : received;
    title.textContent = labels[record.state] || 'Download status';
    file.textContent = [record.variant?.repository, record.variant?.path].filter(Boolean).join(' / ');
    const percent = known ? Math.floor(value / total * 100) : null;
    if (known && record.state !== 'VERIFYING') { progress.max = total; progress.value = value; }
    else progress.removeAttribute('value');
    progress.setAttribute('aria-valuetext', record.state === 'VERIFYING' ? 'Checking the downloaded file' :
      known ? `${percent}% downloaded` : 'Download size unavailable');
    amount.textContent = known ? `${percent}% · ${bytes(value)} of ${bytes(total)}` : `${bytes(value)} downloaded`;
    status.textContent = record.state === 'VERIFYING' ? 'Download received. Checking SHA-256 before adding it to your library…' :
      record.state === 'COMPLETED' ? ['Verified and added to Local models. Loading is a separate action.', record.notice].filter(Boolean).join(' ') :
      record.state === 'FAILED' && record.resumable === false ? 'The partial file was discarded. Cancel this download, then choose another file or revision.' :
      record.state === 'FAILED' ? 'The download stopped. Resume continues from the partial file; Cancel discards it. A new download can start after either.' :
      record.state === 'PAUSED' ? (record.notice || 'Your partial file is kept. Resume when you are ready.') :
      record.notice || ''; // Backend notice: retry cause with attempt count, or a wait for the network.
    error.textContent = record.error || failure;
    controls.pause.hidden = record.state !== 'DOWNLOADING';
    controls.resume.hidden = !record.variant || record.resumable === false || !['PAUSED', 'FAILED'].includes(record.state);
    controls.cancel.hidden = ['COMPLETED', 'CANCELLING'].includes(record.state);
    controls.dismiss.hidden = record.state !== 'COMPLETED';
    Object.values(controls).forEach(button => { button.disabled = pending; });
  }
  // A new record replaces the card: a stale action failure goes, and a dismissal only covers the completed download it was given for (a later download with the same file name shows again).
  const show = next => { record = next; failure = ''; if (next?.state !== 'COMPLETED') dismissedFile = null; if (active()) paint(); };
  // A new search clears a verified card that is still shown.
  show.dismissCompleted = () => { if (record?.state === 'COMPLETED') dismissedFile = record.fileName; if (active()) paint(); };
  return show;
}

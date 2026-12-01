import { bytes, element } from './model-library.js';

const labels = { DOWNLOADING: 'Downloading model', VERIFYING: 'Verifying SHA-256', PAUSING: 'Pausing download',
  PAUSED: 'Download paused', CANCELLING: 'Cancelling download', FAILED: 'Download failed', COMPLETED: 'Download verified' };
export function create(root, send, active = () => true) {
  const title = element('h3'), file = element('p'), progress = element('progress'), amount = element('p');
  const status = element('p', null, 'small muted'), error = element('p', null, 'error'), actions = element('div', null, 'page-actions');
  root.className = 'download-progress'; root.setAttribute('aria-label', 'Model download');
  progress.setAttribute('aria-label', 'Model download progress'); status.setAttribute('role', 'status');
  let record, pending = false, failure = '';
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
  root.replaceChildren(title, file, progress, amount, status, error, actions);
  function paint() {
    root.hidden = !record || record.state === 'IDLE'; if (root.hidden) return;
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
      record.state === 'COMPLETED' ? 'Verified and added to Local models. Loading is a separate action.' :
      record.state === 'PAUSED' ? (record.notice || 'Your partial file is kept. Resume when you are ready.') :
      record.notice || ''; // Backend notice: retry cause with attempt count, or a wait for the network.
    error.textContent = record.error || failure;
    controls.pause.hidden = record.state !== 'DOWNLOADING';
    controls.resume.hidden = !record.variant || !['PAUSED', 'FAILED'].includes(record.state);
    controls.cancel.hidden = ['COMPLETED', 'CANCELLING'].includes(record.state);
    Object.values(controls).forEach(button => { button.disabled = pending; });
  }
  return next => { record = next; if (active()) paint(); };
}

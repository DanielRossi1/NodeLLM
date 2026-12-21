import { openDialog } from './dialog-open.js';
import { confirmAction } from './confirm-dialog.js';
import * as api from './api.js';
import { pollTimer } from './poll-backoff.js';
import * as native from './native.js';
import { card, matches, sorted } from './admin-keys.js';
import { keyFilters } from './admin-pages.js';
import { bind as bindConnect } from './connect-device.js';
import { withDeadline } from './deadline.js';
import { existingUserOf, forgetBody, invalidControlOf, keyFormControls, nameTaken, purgeAllowed, userForName } from './admin-identity.js';

const confirmations = {
  suspend: item => `Suspend the key for ${item.name || item.userId}? Its queued and running requests will be stopped. You can reactivate it at any time.`,
  revoke: item => `Revoke the key for ${item.name || item.userId}? It stops working immediately and cannot be reactivated. It stays in the archive.`,
};
const FORGET_DEADLINE_MS = 15000;
const done = { suspend: 'Key suspended.', resume: 'Key reactivated.', revoke: 'Key revoked. It stays in the archive.', forget: 'Key deleted from the archive.' };

export function bind(view) {
  if (!native.available() || view !== 'clients') return () => {};
  let active = true, editing = null, filter = 'ALL', items = [], attachTo = null, stamp = '';
  const open = new Set();
  const client = api.sessionClient();
  const field = id => document.getElementById(id);
  const status = message => { if (active) field('admin-status').textContent = message; };
  const connect = bindConnect(client, field, () => active);
  const profiles = { concise: [256, 20000], balanced: [512, 100000], extended: [2048, 500000] };
  const close = () => {
    editing = null; attachTo = null; field('client-form').reset(); field('client-user').disabled = false; field('client-editor').hidden = true; field('client-attach-row').hidden = true;
    field('client-editor-title').textContent = 'New key'; field('client-save').textContent = 'Create key';
  };
  const reveal = () => { field('client-editor').hidden = false; field('client-editor').scrollIntoView({ block: 'start' }); field(editing ? 'client-expiry' : 'client-user').focus(); };
  field('client-new').onclick = () => { close(); reveal(); };
  field('client-reset').onclick = close;
  field('client-user').oninput = () => { attachTo = null; field('client-attach-row').hidden = true; field('client-attach').checked = false; };
  field('token-profile').onchange = event => {
    const profile = profiles[event.target.value]; if (profile) { field('client-maximum').value = profile[0]; field('client-daily').value = profile[1]; }
  };
  for (const id of ['client-maximum', 'client-daily']) field(id).oninput = () => field('token-profile').value = 'custom';
  const copyLabel = field('secret-copy').textContent, resetCopy = () => { field('secret-copy').textContent = copyLabel; };
  field('secret-dismiss').onclick = () => { field('client-secret').value = ''; field('issued-secret').hidden = true; resetCopy(); connect.clear(); };
  field('secret-copy').onclick = async () => {
    const input = field('client-secret');
    try { await navigator.clipboard.writeText(input.value); }
    catch { input.focus(); input.select(); document.execCommand('copy'); }
    field('secret-copy').textContent = 'Copied';
  };
  document.querySelectorAll('[data-key-filter]').forEach(button => button.onclick = () => { filter = button.dataset.keyFilter; paint(); });
  // The control the server named is marked aria-invalid and focused; editing the form clears the marks.
  const clearInvalid = () => { for (const id of Object.values(keyFormControls)) field(id).removeAttribute('aria-invalid'); };
  const markInvalid = id => { if (!id) return; field(id).setAttribute('aria-invalid', 'true'); field(id).focus(); };
  field('client-form').addEventListener('input', clearInvalid); field('client-form').addEventListener('change', clearInvalid);
  field('client-form').onsubmit = async event => {
    event.preventDefault(); clearInvalid(); field('client-save').disabled = true;
    const body = { expiresAt: field('client-expiry').value ? new Date(field('client-expiry').value).getTime() : 0,
      priority: field('client-priority').value, maximumTokens: Number(field('client-maximum').value), dailyTokenLimit: Number(field('client-daily').value) };
    if (!editing) {
      body.userId = field('client-user').value.trim();
      if (field('client-attach').checked) body.attachToUser = attachTo || userForName(items, body.userId);
      if (field('client-attach').checked && !body.attachToUser) { status('The existing key list changed. Reload and try again.'); field('client-save').disabled = false; return; }
    }
    try {
      const result = await client(editing ? `/api/admin/clients/${editing}` : '/api/admin/clients', { method: editing ? 'PATCH' : 'POST', body: JSON.stringify(body) });
      if (!active) return;
      close();
      if (result.secret) { resetCopy(); field('client-secret').value = result.secret; connect.issued(result.secret); field('issued-secret').hidden = false; field('issued-secret').scrollIntoView({ block: 'start' }); }
      await refresh(); status(result.secret ? 'Key created.' : 'Changes saved.');
    } catch (error) { if (nameTaken(error)) { attachTo = existingUserOf(error); field('client-attach-row').hidden = false; } markInvalid(invalidControlOf(error)); status(error.message); }
    finally { if (active) field('client-save').disabled = false; }
  };
  const edit = item => {
    const config = item.settings; editing = item.id;
    field('client-user').value = item.name || item.userId; field('client-user').disabled = true; field('client-priority').value = item.level;
    field('client-maximum').value = config.maximumTokens; field('client-daily').value = config.dailyTokenLimit; field('token-profile').value = 'custom';
    field('client-expiry').value = config.expiresAt ? new Date(config.expiresAt - new Date(config.expiresAt).getTimezoneOffset() * 60000).toISOString().slice(0, 16) : '';
    field('client-editor-title').textContent = `Edit ${item.name || item.userId}`; field('client-save').textContent = 'Save changes'; reveal();
  };
  const action = name => async item => {
    if (confirmations[name] && !await confirmAction({ title: name === 'revoke' ? 'Revoke this key?' : 'Suspend this key?', text: confirmations[name](item), confirmLabel: name === 'revoke' ? 'Revoke' : 'Suspend' })) return;
    const [method, path] = name === 'revoke' ? ['DELETE', ''] : ['POST', `/${name}`];
    try { await client(`/api/admin/clients/${item.id}${path}`, { method }); if (!active) return; await refresh(); status(done[name]); }
    catch (error) { status(error.message); }
  };
  // Deleting from the archive asks for a dialog, with the purge option unchecked by default.
  const forget = item => {
    const dialog = field('forget-dialog'); field('forget-text').textContent = `Delete ${item.name || item.userId} from the archive?`;
    field('forget-purge').checked = false; field('forget-purge').disabled = !purgeAllowed(item.status);
    dialog.onclose = async () => {
      dialog.onclose = null;
      if (dialog.returnValue !== 'confirm') return;
      try {
        const result = await withDeadline(client(`/api/admin/clients/${item.id}/forget`, { method: 'POST', body: forgetBody(field('forget-purge').checked) }),
          FORGET_DEADLINE_MS, 'The node did not confirm the deletion in time. Refresh the list to see whether the key was removed.');
        if (!active) return; await refresh(); status(result.dataDeleted ? 'Key and its data deleted.' : done.forget);
      } catch (error) { status(error.message); }
    };
    dialog.returnValue = ''; // a stale 'confirm' from an earlier opening must not survive Escape or Back
    openDialog(dialog);
  };
  const actions = { edit, suspend: action('suspend'), resume: action('resume'), revoke: action('revoke'), forget };

  function paint() {
    const list = field('client-list'); list.replaceChildren();
    for (const id of Object.keys(keyFilters)) field('client-list').closest('.key-page').querySelector(`[data-key-count="${id}"]`).textContent = `(${items.filter(item => matches(id, item.status)).length})`;
    document.querySelectorAll('[data-key-filter]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.keyFilter === filter)));
    const shown = sorted(items).filter(item => matches(filter, item.status));
    if (!shown.length) list.append(Object.assign(document.createElement('p'), { className: 'muted', textContent: items.length ? 'No keys in this list.' : 'No keys yet. Create one to connect a client.' }));
    for (const item of shown) list.append(card(item, actions, open));
  }
  const poll = pollTimer(() => refresh());
  async function refresh() {
    poll.clear();
    if (!active) return;
    try {
      const result = await client('/api/admin/clients'); if (!active) return;
      const next = JSON.stringify(result.clients); items = result.clients;
      if (next !== stamp) { stamp = next; paint(); } // an unchanged list keeps its buttons: a repaint every poll would eat taps and focus
      const live = items.filter(item => item.status === 'ACTIVE').length;
      status(items.length ? `${live} active out of ${items.length} registered keys` : 'No registered keys.');
    } catch (error) { status(error.message); }
    if (active) poll.arm(10000);
  }
  refresh();
  return () => { active = false; poll.dispose(); connect.clear(); };
}

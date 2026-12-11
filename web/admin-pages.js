import { connectPanel, keyQrMarkup } from './connect-device.js';

export const keyFilters = { ALL: 'All', ACTIVE: 'Active', SUSPENDED: 'Suspended', ARCHIVE: 'Revoked and expired' };
const filterButtons = () => Object.entries(keyFilters)
  .map(([id, label]) => `<button type="button" data-key-filter="${id}" aria-pressed="${id === 'ALL'}">${label} <span data-key-count="${id}"></span></button>`).join('');

export const clients = () => `<div class="key-page"><div class="page-heading"><div><h2>Client keys</h2>
<p id="admin-status" class="muted small" role="status">Loading…</p></div><button class="primary" type="button" id="client-new">Create key</button></div>
${connectPanel()}
<div id="issued-secret" class="panel" hidden><h3>Save this key</h3><p>This secret is shown only once. Copy it to your client before closing.</p>
<input id="client-secret" readonly aria-label="New key">${keyQrMarkup()}<div class="page-actions"><button class="secondary" type="button" id="secret-copy">Copy key</button><button class="secondary" type="button" id="secret-dismiss">I have copied the key</button></div></div>
<section id="client-editor" class="panel" hidden><h3 id="client-editor-title">New key</h3><form id="client-form">
<label for="client-user">Client name</label><input id="client-user" required maxlength="64" placeholder="e.g. laptop">
<div id="client-attach-row" hidden><label class="remember-access"><input id="client-attach" type="checkbox"> Add as another key for the existing user</label><p class="small muted">This name is already used by a key. Check this only for the same person on a second device.</p></div>
<label for="client-expiry">Expiry</label><input id="client-expiry" type="datetime-local"><p class="small muted">Leave blank for a key that never expires.</p>
<label for="client-priority">Queue priority</label><select id="client-priority"><option value="HIGH">High</option><option value="NORMAL" selected>Normal</option><option value="LOW">Low</option></select>
<label for="token-profile">Token profile</label><select id="token-profile"><option value="balanced">Balanced</option><option value="concise">Concise</option><option value="extended">Extended</option><option value="custom">Custom</option></select>
<label for="client-maximum">Output tokens per request</label><input id="client-maximum" type="number" min="1" max="2048" value="512" required>
<label for="client-daily">Daily output token budget (UTC)</label><input id="client-daily" type="number" min="1" max="100000000" value="100000" required>
<div class="page-actions"><button class="primary" id="client-save">Create key</button><button type="button" class="secondary" id="client-reset">Cancel</button></div></form>
<p class="notice">Phone requests always take priority over clients. Client key and endpoint priorities are combined. Output tokens are reserved when queued and counted on completion.</p></section>
<div class="segmented key-filters" role="group" aria-label="Filter keys">${filterButtons()}</div>
<div id="client-list" class="admin-list"></div>
<dialog id="forget-dialog" aria-labelledby="forget-title"><form method="dialog" id="forget-form"><h2 id="forget-title">Delete key from archive</h2><p id="forget-text"></p><label class="remember-access"><input id="forget-purge" type="checkbox"> Also delete this user's chats, files, knowledge, prompts, activity and skills</label><p class="small muted">Only when no other key uses this user. Deleted data cannot be recovered.</p><div class="page-actions"><button type="submit" class="secondary" value="cancel">Cancel</button><button type="submit" class="danger" value="confirm">Delete key</button></div></form></dialog></div>`;

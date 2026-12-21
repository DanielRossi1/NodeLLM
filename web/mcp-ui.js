import { element, button, status } from './settings-ui.js';
import { toggleSwitch } from './toggle-switch.js';
import { confirmAction } from './confirm-dialog.js';
import { serverConfirmation, toolConfirmation, switchBody, toolPath, isSensitive, ALWAYS_ASKS_NOTE, SERVER_SCOPE_NOTE } from './mcp-auto-approve.js';

// Copy for a server's health, as the node reports it. New servers are disabled until the master reviews their tools.
// A healthy enabled server returns no text: its switch already says so, and repeating it would be a second "Enabled".
export function stateText(server) {
  if (!server.enabled) return 'Disabled — review tools, then enable';
  if (server.state === 'refused') return 'Refused by the server — check the access token, then Refresh servers';
  if (server.state === 'unreachable') return `Unreachable — retry in ${server.retryInSeconds} s, or Refresh servers now`;
  return '';
}

// The confirmation before enabling: it names the tools the model may use, so the review happens first.
export function enableSummary(name, tools) {
  const text = tools.length
    ? `The model can use these tools when node policy allows them: ${tools.map(tool => tool.name).join(', ')}. Tools you untick stay off.`
    : 'This server returned no tools, so enabling it offers nothing yet.';
  return { title: `Enable “${name}”?`, text, confirmLabel: 'Enable server' };
}

// The built-in server has the fixed id used by the node (BuiltinTools.SERVER_ID). It has no URL or token and cannot be removed.
export const builtinNote = 'Built into the app: no URL or token, and it cannot be removed. Turn it off, or untick tools to limit it.';
export function isBuiltinServer(server) { return server.id === 'builtin'; }
export function removable(server) { return !isBuiltinServer(server); }

// Android service bridges of the built-in server: the permission state is shown next to each switch, as the node reports it.
export function permissionText(service) { return service.permissionGranted ? 'Android permission: granted' : 'Android permission: not granted'; }
export function serviceStateText(service) {
  if (service.enabled && !service.permissionGranted) return 'On, but Android permission is not granted: the tool answers “Android permission not granted.”';
  if (service.enabled) return 'On: the model can use this tool when node policy allows it.';
  if (service.requestDenied) return 'Off: Android did not grant the permission. Turn the switch on to ask again.';
  return 'Off: the model cannot see this tool.';
}

// A switch whose state is the one the node reports: after `change` settles (saved, refused or answered later by Android),
// the switch shows the node's state again, so a tap alone never leaves it on.
// `state` is a value or a function: a function is read again when the change settles, so a saved change stays shown.
export function nodeSwitch({ label, state, ariaLabel, change }) {
  const current = () => (typeof state === 'function' ? state() : state);
  const toggle = toggleSwitch({ label, checked: current(), ariaLabel, onChange: checked => change(checked).finally(() => { input.checked = current(); }) });
  const input = toggle.querySelector('input');
  return toggle;
}
// "Run without asking" for a whole server is offered only while the server is enabled: a disabled server never runs, marked or not.
export const showsServerAutoApprove = server => server?.enabled === true;
export const DISABLED_AUTO_NOTE = 'Enable the server to choose whether its tools run without asking.';
// One switch per Android service bridge of the built-in server; ON asks the phone for the Android permission.
export function serviceSwitch(service, change) { return nodeSwitch({ label: service.label, state: service.enabled, ariaLabel: service.label, change }); }
// The enable switch of a server: it is shown only while the server is enabled, and turning it off disables it.
export function enabledSwitch(server, change) { const label = `${server.name} enabled`; return nodeSwitch({ label, state: true, ariaLabel: label, change }); }

// Certificate trust. The node accepts trust settings only for https:// addresses; plain http has no certificate to trust.
export function isHttps(url) { return /^https:\/\//i.test(String(url ?? '').trim()); }
const trustModes = [
  { mode: 'system', label: 'System (default)' },
  { mode: 'userCa', label: 'Certificates installed on this phone' },
  { mode: 'pinned', label: "Pin this server's certificate" },
];
const trustNames = { system: 'System', userCa: 'Phone-installed CAs', pinned: 'Pinned certificate' };
const pinWarning = 'Pinning skips the host-name check, so this certificate is accepted whatever name the address uses. It stops working when the server presents a different certificate, such as after a renewal; pin the new certificate then.';
// Short label for a server row, as the node reports the mode.
export function trustText(server) {
  if (!isHttps(server.url)) return 'Certificate trust: not used on plain http';
  return `Certificate trust: ${trustNames[server.tlsTrust?.mode] ?? trustNames.system}`;
}
// The "tlsTrust" object the node stores: the fingerprint only for a pinned certificate.
export function trustBody(mode, sha256 = null) { return mode === 'pinned' ? { mode, sha256 } : { mode }; }
// The SHA-256 as upper-case byte pairs, so the master can compare it with the server owner's copy.
export function formatFingerprint(hex) { return String(hex ?? '').toUpperCase().match(/[0-9A-F]{2}/g)?.join(' ') ?? ''; }
export function certificateLines(certificate) {
  return [
    `Subject: ${certificate.subject}`,
    `Issuer: ${certificate.issuer}`,
    `Valid from ${certificate.notBefore} to ${certificate.notAfter}`,
    certificate.selfSigned
      ? 'Self-signed: no certificate authority vouches for this certificate. Confirm its fingerprint with the server owner.'
      : 'Issued by a certificate authority. Pinning still accepts only this one certificate.',
    `SHA-256: ${formatFingerprint(certificate.sha256)}`,
  ];
}
// The reason the node last failed to reach a server, as its listing reports it (null when fine).
export function lastErrorText(server) { return server.lastError ? `Last error: ${server.lastError}` : ''; }

// Certificate trust control, used by the add form and by each https server's edit area. A pinned certificate is saved only
// after "Check certificate" reads it for the address on screen and the master confirms its fingerprint.
// `check(url)` is the probe request; `trust` is the server's current setting, if any.
export function trustEditor({ getUrl, check, trust = { mode: 'system' } }) {
  const root = element('div', null, 'mcp-trust'), label = element('label', 'Certificate trust'), select = element('select');
  for (const { mode, label: text } of trustModes) { const option = element('option', text); option.value = mode; select.append(option); }
  label.append(select);
  const pin = element('div', null, 'mcp-trust-pin'), details = element('div'), checkButton = button('Check certificate', () => probe());
  const confirmBox = element('label', null, 'mcp-enable'), confirm = element('input');
  confirm.type = 'checkbox';
  confirmBox.append(confirm, element('span', 'I have compared this SHA-256 with the fingerprint from the server owner.'));
  pin.append(checkButton, details, element('p', pinWarning, 'small muted'), confirmBox);
  const error = element('p', null, 'small mcp-error');
  error.setAttribute('role', 'alert');
  root.append(label, pin, error);
  let certificate = null, certificateUrl = '', savedPin = trust.mode === 'pinned' ? trust.sha256 : null;
  select.value = trust.mode;
  const address = () => String(getUrl() ?? '').trim();
  // A checked certificate applies only to the address it was read from; changing the address asks for a new check.
  const shown = () => (certificate && certificateUrl === address() ? certificate : null);
  const fail = message => { error.textContent = message; };
  function render() {
    const current = shown();
    pin.hidden = select.value !== 'pinned';
    details.replaceChildren();
    if (current) for (const line of certificateLines(current)) details.append(element('p', line, 'small'));
    else if (savedPin) details.append(element('p', `Pinned now: ${formatFingerprint(savedPin)}`, 'small'));
    else details.append(element('p', 'Check the certificate before saving a pin.', 'small muted'));
    confirmBox.hidden = !current;
    if (!current) confirm.checked = false;
  }
  async function probe() {
    const url = address();
    if (!isHttps(url)) { fail('Enter an https:// address to check its certificate. Plain http has no certificate to pin.'); return; }
    checkButton.disabled = true; fail('');
    try {
      const data = await check(url);
      if (url !== address()) return;
      certificate = data; certificateUrl = url; confirm.checked = false; render();
    } catch (failure) { certificate = null; fail(`Could not check the certificate: ${failure.message}`); render(); }
    finally { checkButton.disabled = false; }
  }
  // The setting to save. Throws with the reason when a pinned certificate is not yet checked and confirmed.
  function value() {
    if (select.value !== 'pinned') return trustBody(select.value);
    const current = shown();
    if (current) {
      if (!confirm.checked) throw new Error('Confirm the fingerprint before pinning this certificate.');
      return trustBody('pinned', current.sha256);
    }
    if (savedPin) return trustBody('pinned', savedPin);
    throw new Error('Check the certificate, then confirm its fingerprint, before pinning it.');
  }
  // The add form sends a trust setting only for https; a plain http address sends none.
  function payload() { return isHttps(address()) ? value() : null; }
  function refresh() { root.hidden = !isHttps(address()); if (!isHttps(address())) fail(''); render(); }
  function reset() { certificate = null; certificateUrl = ''; savedPin = null; select.value = 'system'; fail(''); refresh(); }
  select.onchange = () => { fail(''); render(); };
  refresh();
  return { element: root, payload, refresh, reset, fail };
}

export function markup() {
  return `<section id="mcp-servers" data-node-panel="mcp" hidden aria-labelledby="mcp-title"><h2 id="mcp-title">MCP servers</h2>
<p>Connect tools from servers you trust. New servers start disabled: review their tools, then enable them. Node permissions still apply to every call.</p>
<form data-mcp-add><label for="mcp-name">Server name</label><input id="mcp-name" maxlength="40" required>
<label for="mcp-url">Server URL (https://, or http:// on this local network)</label><input id="mcp-url" type="url" maxlength="2048" placeholder="https://example.org/mcp" required>
<label class="mcp-enable"><input id="mcp-plain" type="checkbox"> Allow unencrypted connection (plain http)</label>
<p class="small muted">Plain http works only for localhost or a local-network address, and its traffic is not encrypted. Access tokens need https://; localhost is allowed for local tests.</p><div data-mcp-trust-slot></div>
<label for="mcp-token">Access token (optional)</label><input id="mcp-token" type="password" autocomplete="off" maxlength="512">
<p class="small muted">Tokens are encrypted on this phone and are never displayed again.</p><button type="submit" class="primary">Add server</button></form>
<div class="actions"><button type="button" class="secondary" data-mcp-refresh>Refresh servers</button></div><div data-mcp-list></div><p data-library-status role="status"></p></section>`;
}

export function bind(client) {
  const root = document.querySelector('#mcp-servers'), form = root.querySelector('[data-mcp-add]');
  let active = true, busy = false, revision = 0, reloadQueued = false;
  const field = selector => root.querySelector(selector);
  const controls = () => root.querySelectorAll('button,input,select');
  const probeCertificate = url => client('/api/admin/mcp/servers/certificate', { method: 'POST', body: JSON.stringify({ url }) });
  async function run(action, secret = '') {
    if (busy || !active) return;
    busy = true; controls().forEach(value => value.disabled = true);
    try { await action(); } catch (error) { if (active) status(root, `${secret ? error.message.split(secret).join("[redacted]") : error.message} Refresh servers to check the current settings.`); }
    finally { busy = false; if (active) controls().forEach(value => value.disabled = false); if (active && reloadQueued) { reloadQueued = false; run(load); } }
  }
  async function load() {
    const captured = ++revision, data = await client('/api/admin/mcp');
    if (!active || captured !== revision) return;
    const list = field('[data-mcp-list]'); list.replaceChildren();
    for (const problem of data.fileProblems ?? []) list.append(element('p', problem, 'small mcp-error'));
    if (!data.servers.length) list.append(element('p', 'No MCP servers. Add a trusted server to make its tools available.', 'muted'));
    for (const server of data.servers) list.append(serverItem(server));
  }
  function serverItem(server) {
    const builtin = !removable(server);
    const item = element('section', null, 'mcp-server'), heading = element('div', null, 'settings-row'), title = element('div');
    title.append(element('h3', server.name));
    if (builtin) title.append(element('p', builtinNote, 'small muted'));
    else title.append(element('p', server.url, 'small muted'), element('p', server.hasToken ? 'Access token saved' : 'No access token', 'small muted'), element('p', trustText(server), 'small muted'));
    const state = stateText(server);
    if (state) title.append(element('p', state, 'small muted'));
    const lastError = lastErrorText(server);
    if (lastError) title.append(element('p', lastError, 'small mcp-error'));
    if (server.allowUnencrypted) title.append(element('p', 'Unencrypted connection allowed (plain http)', 'small muted'));
    const path = `/api/admin/mcp/${encodeURIComponent(server.id)}`, tools = element('div');
    const toggle = server.enabled ? enabledSwitch(server, checked => run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ enabled: checked }) }); await load(); })) : button('Enable server', () => enableServer(server, path, tools));
    heading.append(title, toggle); item.append(heading, showsServerAutoApprove(server) ? autoServerSwitch(server, path) : element('p', DISABLED_AUTO_NOTE, 'small muted'));
    if (builtin && showsServerAutoApprove(server)) item.append(element('p', SERVER_SCOPE_NOTE, 'small muted'));
    if (builtin) item.append(servicesList(server, path));
    // The built-in tools are named at once, from the node; they are not reviewed through a server connection.
    if (builtin) client(`${path}/tools`, { method: 'POST', body: '{}' }).then(data => { if (active) renderTools(server, path, tools, data.tools); }).catch(error => { if (active) tools.append(element('p', error.message, 'small muted')); });
    if (!builtin) serverActions(server, path, tools, item);
    item.append(tools);
    return item;
  }
  // The switch changes only once Android answers: the list reloads with the node's state, and a denial shows the state again.
  function servicesList(server, path) {
    const list = element('div', null, 'mcp-services');
    for (const service of server.services) {
      const item = element('div', null, 'mcp-service');
      item.append(serviceSwitch(service, checked => run(async () => {
        const data = await client(`${path}/services/${encodeURIComponent(service.id)}`, { method: 'PUT', body: JSON.stringify({ enabled: checked }) });
        status(root, data.state === 'permission-requested' ? 'Allow the Android permission on the phone to turn this on.' : 'Built-in service saved. Node permissions still apply.');
        await load();
      })), element('p', service.description, 'small muted'), element('p', permissionText(service), 'small muted'), element('p', serviceStateText(service), 'small muted'));
      list.append(item);
    }
    return list;
  }
  // "Run without asking": the master's mark for every call to this server. Turning it on asks first; turning it off saves at once.
  function autoServerSwitch(server, path) {
    return nodeSwitch({ label: 'Run without asking', state: () => server.autoApprove === true, ariaLabel: `${server.name} runs without asking`,
      change: checked => (checked ? confirmAction(serverConfirmation(server)) : Promise.resolve(true)).then(ok => (ok
        ? run(async () => { await client(path, { method: 'PUT', body: switchBody(checked) }); server.autoApprove = checked;
          if (active) status(root, checked ? 'Calls to this server run without asking. Node policy still applies.' : 'Calls to this server ask again.'); await load(); })
        : undefined)) });
  }
  // Actions of an external server: refresh its tools, remove it, and replace or clear its token.
  function serverActions(server, path, tools, item) {
    const actions = element('div', null, 'actions');
    const remove = button('Remove server', async () => { if (await confirmAction({ title: 'Remove this MCP server?', text: `Remove “${server.name}” and its saved token?`, confirmLabel: 'Remove server' })) run(async () => { await client(path, { method: 'DELETE' }); await load(); }); });
    actions.append(button('Refresh tools', () => run(() => reviewTools(server, path, tools))), remove); item.append(actions);
    const tokenLabel = element('label', 'Replace access token'), token = element('input'); token.type = 'password'; token.maxLength = 512; token.autocomplete = 'off'; tokenLabel.append(token);
    const tokenActions = element('div', null, 'actions');
    tokenActions.append(button('Save token', () => { if (!token.value) { status(root, 'Paste a token before saving it.'); return; } const value = token.value; token.value = ''; run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ token: value }) }); await load(); }, value); }));
    if (server.hasToken) tokenActions.append(button('Remove token', async () => { if (await confirmAction({ title: 'Remove access token?', text: `Remove the access token for “${server.name}”?`, confirmLabel: 'Remove token' })) run(async () => { await client(path, { method: 'PUT', body: '{"token":""}' }); await load(); }); }));
    item.append(tokenLabel, tokenActions);
    if (isHttps(server.url)) {
      // Editing the trust setting: a pinned certificate is checked and confirmed in the editor before it is saved.
      const trust = trustEditor({ getUrl: () => server.url, check: probeCertificate, trust: server.tlsTrust });
      const trustActions = element('div', null, 'actions');
      trustActions.append(button('Save certificate trust', () => {
        let tlsTrust;
        try { tlsTrust = trust.payload(); } catch (failure) { trust.fail(failure.message); return; }
        run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ tlsTrust }) }); if (active) status(root, 'Certificate trust saved. Node permissions still apply.'); await load(); });
      }));
      item.append(trust.element, trustActions);
    }
  }
  // Enable lists the discovered tools first, then asks; a server that cannot be listed is not enabled.
  function enableServer(server, path, tools) {
    run(async () => {
      const data = await reviewTools(server, path, tools); if (!active || !data) return;
      if (!await confirmAction({ ...enableSummary(server.name, data.tools), danger: false })) { status(root, 'The server stays disabled.'); return; }
      await client(path, { method: 'PUT', body: JSON.stringify({ enabled: true }) }); if (active) status(root, 'Server enabled. Node permissions still apply.'); await load();
    });
  }
  // Lists the tools (the master's retry too) and shows one choice per tool; unticking saves at once.
  async function reviewTools(server, path, container) {
    const data = await client(`${path}/tools`, { method: 'POST', body: '{}' }); if (!active) return null;
    renderTools(server, path, container, data.tools);
    status(root, 'Tools listed. Untick any tool to keep it off, then enable the server.');
    return data;
  }
  function renderTools(server, path, container, tools) {
    container.replaceChildren();
    if (!tools.length) container.append(element('p', 'This server returned no tools.', 'muted'));
    const disabled = new Set(server.disabledTools);
    for (const tool of tools) {
      const text = element('span', null, 'mcp-tool-text'); text.append(element('strong', tool.name), element('span', tool.description, 'small muted'));
      const label = toggleSwitch({ label: text, ariaLabel: tool.name, checked: !disabled.has(tool.name), onChange: checked => {
        const choice = label.querySelector('input');
        // Another change is running: run() would skip this one, so the switch goes back and nothing is recorded.
        if (busy) { choice.checked = !checked; status(root, 'Another change is being saved. Try again in a moment.'); return; }
        const next = new Set(disabled); if (checked) next.delete(tool.name); else next.add(tool.name);
        // The local set changes only after the node accepted the new list; a failure shows the saved state again.
        run(async () => { try { await client(path, { method: 'PUT', body: JSON.stringify({ disabledTools: [...next] }) }); disabled.clear(); next.forEach(name => disabled.add(name)); server.disabledTools = [...disabled]; if (active) status(root, 'Tool availability saved. Node permissions still apply.'); }
          catch (error) { if (active) choice.checked = !disabled.has(tool.name); throw error; } });
      } });
      // The second switch marks this tool alone; a tool the server marks as sensitive asks first (camera, microphone).
      const row = element('div', null, 'mcp-tool-row');
      row.append(label, isSensitive(server, tool.name) ? element('p', ALWAYS_ASKS_NOTE, 'small muted') : autoToolSwitch(server, path, tool.name));
      container.append(row);
    }
  }
  function autoToolSwitch(server, path, name) {
    const marked = () => (server.autoApproveTools ?? []).includes(name);
    return nodeSwitch({ label: 'Run without asking', state: marked, ariaLabel: `${name} runs without asking`,
      change: checked => (checked ? confirmAction(toolConfirmation(server, name)) : Promise.resolve(true)).then(ok => (ok
        ? run(async () => { await client(toolPath(server, name), { method: 'PUT', body: switchBody(checked) });
          server.autoApproveTools = checked ? [...(server.autoApproveTools ?? []), name] : (server.autoApproveTools ?? []).filter(item => item !== name);
          if (active) status(root, checked ? 'This tool runs without asking. Node policy still applies.' : 'This tool asks again.'); })
        : undefined)) });
  }
  const addTrust = trustEditor({ getUrl: () => field('#mcp-url').value, check: probeCertificate });
  field('[data-mcp-trust-slot]').append(addTrust.element);
  field('#mcp-url').addEventListener('input', addTrust.refresh);
  form.onsubmit = event => { event.preventDefault(); if (busy || !active) return; const token = field('#mcp-token').value; // a busy page keeps the typed token
    let tlsTrust;
    try { tlsTrust = addTrust.payload(); } catch (failure) { addTrust.fail(failure.message); return; }
    const body = { name: field('#mcp-name').value.trim(), url: field('#mcp-url').value.trim(), allowUnencrypted: field('#mcp-plain').checked, ...(tlsTrust ? { tlsTrust } : {}), ...(token ? { token } : {}) };
    run(async () => { field('#mcp-token').value = ''; await client('/api/admin/mcp', { method: 'POST', body: JSON.stringify(body) }); if (active) { form.reset(); addTrust.reset(); status(root, 'Server added and disabled. Refresh tools to review them, then enable it.'); await load(); } }, token);
  };
  field('[data-mcp-refresh]').onclick = () => run(load); run(load);
  // The phone reports a finished Android permission prompt as an update: the switches then show the new state.
  const reload = () => { if (busy) reloadQueued = true; else run(load); }; window.addEventListener('nodellm:updated', reload);
  return () => { active = false; revision++; window.removeEventListener('nodellm:updated', reload); root.querySelectorAll('input[type=password]').forEach(value => value.value = ''); };
}

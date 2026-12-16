import { element, button, status } from './settings-ui.js';
import { toggleSwitch } from './toggle-switch.js';
import { confirmAction } from './confirm-dialog.js';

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
function nodeSwitch({ label, state, ariaLabel, change }) {
  const toggle = toggleSwitch({ label, checked: state, ariaLabel, onChange: checked => change(checked).finally(() => { input.checked = state; }) });
  const input = toggle.querySelector('input');
  return toggle;
}
// One switch per Android service bridge of the built-in server; ON asks the phone for the Android permission.
export function serviceSwitch(service, change) { return nodeSwitch({ label: service.label, state: service.enabled, ariaLabel: service.label, change }); }
// The enable switch of a server: it is shown only while the server is enabled, and turning it off disables it.
export function enabledSwitch(server, change) { const label = `${server.name} enabled`; return nodeSwitch({ label, state: true, ariaLabel: label, change }); }

export function markup() {
  return `<section id="mcp-servers" data-node-panel="mcp" hidden aria-labelledby="mcp-title"><h2 id="mcp-title">MCP servers</h2>
<p>Connect tools from servers you trust. New servers start disabled: review their tools, then enable them. Node permissions still apply to every call.</p>
<form data-mcp-add><label for="mcp-name">Server name</label><input id="mcp-name" maxlength="40" required>
<label for="mcp-url">Server URL (https://, or http:// on this local network)</label><input id="mcp-url" type="url" maxlength="2048" placeholder="https://example.org/mcp" required>
<label class="mcp-enable"><input id="mcp-plain" type="checkbox"> Allow unencrypted connection (plain http)</label>
<p class="small muted">Plain http works only for localhost or a local-network address, and its traffic is not encrypted. Access tokens need https://; localhost is allowed for local tests.</p>
<label for="mcp-token">Access token (optional)</label><input id="mcp-token" type="password" autocomplete="off" maxlength="512">
<p class="small muted">Tokens are encrypted on this phone and are never displayed again.</p><button type="submit" class="primary">Add server</button></form>
<div class="actions"><button type="button" class="secondary" data-mcp-refresh>Refresh servers</button></div><div data-mcp-list></div><p data-library-status role="status"></p></section>`;
}

export function bind(client) {
  const root = document.querySelector('#mcp-servers'), form = root.querySelector('[data-mcp-add]');
  let active = true, busy = false, revision = 0;
  const field = selector => root.querySelector(selector);
  const controls = () => root.querySelectorAll('button,input');
  async function run(action, secret = '') {
    if (busy || !active) return;
    busy = true; controls().forEach(value => value.disabled = true);
    try { await action(); } catch (error) { if (active) status(root, `${secret ? error.message.split(secret).join("[redacted]") : error.message} Refresh servers to check the current settings.`); }
    finally { busy = false; if (active) controls().forEach(value => value.disabled = false); }
  }
  async function load() {
    const captured = ++revision, data = await client('/api/admin/mcp');
    if (!active || captured !== revision) return;
    const list = field('[data-mcp-list]'); list.replaceChildren();
    if (!data.servers.length) list.append(element('p', 'No MCP servers. Add a trusted server to make its tools available.', 'muted'));
    for (const server of data.servers) list.append(serverItem(server));
  }
  function serverItem(server) {
    const builtin = !removable(server);
    const item = element('section', null, 'mcp-server'), heading = element('div', null, 'settings-row'), title = element('div');
    title.append(element('h3', server.name));
    if (builtin) title.append(element('p', builtinNote, 'small muted'));
    else title.append(element('p', server.url, 'small muted'), element('p', server.hasToken ? 'Access token saved' : 'No access token', 'small muted'));
    const state = stateText(server);
    if (state) title.append(element('p', state, 'small muted'));
    if (server.allowUnencrypted) title.append(element('p', 'Unencrypted connection allowed (plain http)', 'small muted'));
    const path = `/api/admin/mcp/${encodeURIComponent(server.id)}`, tools = element('div');
    const toggle = server.enabled ? enabledSwitch(server, checked => run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ enabled: checked }) }); await load(); })) : button('Enable server', () => enableServer(server, path, tools));
    heading.append(title, toggle); item.append(heading);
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
        const choice = label.querySelector('input'), previous = new Set(disabled); if (checked) disabled.delete(tool.name); else disabled.add(tool.name);
        run(async () => { try { await client(path, { method: 'PUT', body: JSON.stringify({ disabledTools: [...disabled] }) }); server.disabledTools = [...disabled]; if (active) status(root, 'Tool availability saved. Node permissions still apply.'); }
          catch (error) { disabled.clear(); previous.forEach(name => disabled.add(name)); if (active) choice.checked = !disabled.has(tool.name); throw error; } });
      } });
      container.append(label);
    }
  }
  form.onsubmit = event => { event.preventDefault(); const token = field('#mcp-token').value;
    const body = { name: field('#mcp-name').value.trim(), url: field('#mcp-url').value.trim(), allowUnencrypted: field('#mcp-plain').checked, ...(token ? { token } : {}) }; field('#mcp-token').value = '';
    run(async () => { await client('/api/admin/mcp', { method: 'POST', body: JSON.stringify(body) }); if (active) { form.reset(); status(root, 'Server added and disabled. Refresh tools to review them, then enable it.'); await load(); } }, token);
  };
  field('[data-mcp-refresh]').onclick = () => run(load); run(load);
  // The phone reports a finished Android permission prompt as an update: the switches then show the new state.
  const reload = () => run(load); window.addEventListener('nodellm:updated', reload);
  return () => { active = false; revision++; window.removeEventListener('nodellm:updated', reload); root.querySelectorAll('input[type=password]').forEach(value => value.value = ''); };
}

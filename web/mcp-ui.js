import { element, button, status } from './settings-ui.js';
import { confirmAction } from './confirm-dialog.js';
export function markup() {
  return `<section id="mcp-servers" data-node-panel="mcp" hidden aria-labelledby="mcp-title"><h2 id="mcp-title">MCP servers</h2>
<p>Connect tools from servers you trust. The node’s permissions still apply to every call.</p>
<form data-mcp-add><label for="mcp-name">Server name</label><input id="mcp-name" maxlength="40" required>
<label for="mcp-url">HTTPS server URL</label><input id="mcp-url" type="url" maxlength="2048" placeholder="https://example.org/mcp" required>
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
    for (const server of data.servers) {
      const item = element('section', null, 'mcp-server'), heading = element('div', null, 'settings-row'), title = element('div');
      title.append(element('h3', server.name), element('p', server.url, 'small muted'), element('p', server.hasToken ? 'Access token saved' : 'No access token', 'small muted'));
      const enabled = element('input'); enabled.type = 'checkbox'; enabled.checked = server.enabled;
      enabled.setAttribute('aria-label', `Enable ${server.name}`);
      const path = `/api/admin/mcp/${encodeURIComponent(server.id)}`;
      enabled.onchange = () => { const value = enabled.checked; run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ enabled: value }) }); await load(); }).finally(() => { if (active && enabled.isConnected) enabled.checked = server.enabled; }); };
      const enabledLabel = element('label', 'Enabled', 'mcp-enable'); enabledLabel.append(enabled);
      heading.append(title, enabledLabel); item.append(heading);
      const actions = element('div', null, 'actions'), tools = element('div');
      const connect = button('Refresh tools', () => run(async () => {
        const data = await client(`${path}/tools`, { method: 'POST', body: '{}' }); if (!active) return;
        tools.replaceChildren();
        if (!data.tools.length) tools.append(element('p', 'This server returned no tools.', 'muted'));
        const disabled = new Set(server.disabledTools);
        for (const tool of data.tools) {
          const label = element('label', null, 'mcp-tool'), choice = element('input'); choice.type = 'checkbox'; choice.checked = !disabled.has(tool.name);
          const text = element('span'); text.append(element('strong', tool.name), element('span', tool.description, 'small muted'));
          choice.onchange = () => {
            const previous = new Set(disabled); if (choice.checked) disabled.delete(tool.name); else disabled.add(tool.name);
            run(async () => { try { await client(path, { method: 'PUT', body: JSON.stringify({ disabledTools: [...disabled] }) }); server.disabledTools = [...disabled]; if (active) status(root, 'Tool availability saved. Node permissions still apply.'); }
              catch (error) { disabled.clear(); previous.forEach(name => disabled.add(name)); if (active) choice.checked = !disabled.has(tool.name); throw error; } });
          };
          label.append(choice, text); tools.append(label);
        }
        status(root, 'Tools refreshed. Select which tools this server can offer.');
      }));
      const remove = button('Remove server', async () => { if (await confirmAction({ title: 'Remove this MCP server?', text: `Remove “${server.name}” and its saved token?`, confirmLabel: 'Remove server' })) run(async () => { await client(path, { method: 'DELETE' }); await load(); }); });
      actions.append(connect, remove); item.append(actions);
      const tokenLabel = element('label', 'Replace access token'), token = element('input'); token.type = 'password'; token.maxLength = 512; token.autocomplete = 'off'; tokenLabel.append(token);
      const tokenActions = element('div', null, 'actions');
      tokenActions.append(button('Save token', () => { if (!token.value) { status(root, 'Paste a token before saving it.'); return; } const value = token.value; token.value = ''; run(async () => { await client(path, { method: 'PUT', body: JSON.stringify({ token: value }) }); await load(); }, value); }));
      if (server.hasToken) tokenActions.append(button('Remove token', async () => { if (await confirmAction({ title: 'Remove access token?', text: `Remove the access token for “${server.name}”?`, confirmLabel: 'Remove token' })) run(async () => { await client(path, { method: 'PUT', body: '{"token":""}' }); await load(); }); }));
      item.append(tokenLabel, tokenActions, tools); list.append(item);
    }
  }
  form.onsubmit = event => { event.preventDefault(); const token = field('#mcp-token').value;
    const body = { name: field('#mcp-name').value.trim(), url: field('#mcp-url').value.trim(), ...(token ? { token } : {}) }; field('#mcp-token').value = '';
    run(async () => { await client('/api/admin/mcp', { method: 'POST', body: JSON.stringify(body) }); if (active) { form.reset(); status(root, 'Server added. Refresh tools to connect.'); await load(); } }, token);
  };
  field('[data-mcp-refresh]').onclick = () => run(load); run(load);
  return () => { active = false; revision++; root.querySelectorAll('input[type=password]').forEach(value => value.value = ''); };
}

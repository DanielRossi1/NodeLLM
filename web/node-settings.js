import * as mcp from './mcp-ui.js';
// Master-only node settings. Values come from /api/admin/node over the app's native channel.
export const sections = { network: 'LAN access', background: 'Background', priority: 'Priority', tools: 'Tools', models: 'Model downloads', skills: 'Skills', mcp: 'MCP servers' };
export const toolLabels = { 'code.run': 'Code execution', 'web.search': 'Web search', 'web.fetch': 'Read web pages', 'user.ask': 'Ask user questions', 'documents.read': 'Read documents', 'data.csv': 'Parse CSV', 'python.execute': 'Python code', 'project.read_file': 'Read project files', 'project.write_file': 'Write project files', 'skills.read': 'Read utility skills', 'web.images': 'Image search', 'code.execute': 'JavaScript code',
  'project.edit_file': 'Edit project files', 'project.move_file': 'Move project files', 'chat.search': 'Search conversations', 'knowledge.search': 'Search document library', 'skills.create': 'Create utility skills', 'mcp.tools': 'Discover MCP tools', 'deep.research': 'Deep research', 'mcp.call': 'MCP servers', 'skills.run': 'Skills' };
export const endpointLabels = {
  chat: ['Browser chat', 'Conversations from the client web page.'],
  'chat.completions': ['Chat Completions API', 'External services using /v1/chat/completions.'],
};
export const levelLabels = { LOW: 'Low', NORMAL: 'Normal', HIGH: 'High' };
export const decisionLabels = { DENY: 'Deny', ASK: 'Ask', ALLOW: 'Allow' };

const row = (title, text, control) => `<div class="settings-row"><div><h3>${title}</h3><p>${text}</p></div>${control}</div>`;
const choices = (group, options, label) => `<div class="segmented" role="group" aria-label="${label}">${Object.entries(options)
  .map(([value, text]) => `<button type="button" class="secondary" data-choice="${group}" data-value="${value}" aria-pressed="false">${text}</button>`).join('')}</div>`;

export function markup() {
  return `<div class="preferences-layout"><nav class="preferences-nav" aria-label="Node settings">${Object.entries(sections).map(([id,label]) => `<button class="secondary" data-node-section="${id}">${label}</button>`).join('')}</nav>
<section class="preferences-content"><div data-node-panel="network" hidden><form id="port-form"><label for="node-port">HTTPS port</label><input id="node-port" type="number" min="1024" max="65535" required><p class="muted small" id="node-port-note">Static port, applied on restart.</p><button class="primary" type="submit">Save port</button></form>${row('TLS fingerprint','Compare it on the client before trusting the certificate.','<strong id="node-fingerprint" class="fingerprint">—</strong>')}</div>
<div data-node-panel="priority" hidden>${Object.entries(endpointLabels).map(([id,[title,text]]) => row(title,text,choices(`endpoint:${id}`,levelLabels,`Priority ${title}`))).join('')}<p class="muted small">The phone always takes priority over clients; a response already running is allowed to finish.</p></div>
<div data-node-panel="tools" hidden><div id="tool-approval-list" hidden></div>${Object.entries(toolLabels).filter(([id]) => id !== 'skills.run').map(([id,title]) => row(title,`<span data-tool-ready="${id}">—</span>`,choices(`tool:${id}`,decisionLabels,`Permission ${title}`))).join('')}
<form id="search-form"><label for="node-search-key">Brave Search key (optional)</label><input id="node-search-key" type="password" autocomplete="off" maxlength="512"><p class="muted small" id="node-search-state"></p><div class="page-actions"><button class="primary" type="submit">Save key</button><button class="secondary" type="button" id="node-search-remove">Remove key</button></div></form></div>
<section data-node-panel="models" hidden><form id="hub-form"><label for="node-hub-key">Hugging Face token</label><input id="node-hub-key" type="password" autocomplete="off" maxlength="512"><p class="muted small" id="node-hub-state"></p><div class="page-actions"><button class="primary" type="submit">Save token</button><button class="secondary" type="button" id="node-hub-remove">Remove token</button></div></form><form id="model-limit-form"><label for="node-model-limit">Download limit per model (MiB)</label><input id="node-model-limit" type="number" min="64" max="32768" required><button class="primary" type="submit">Save limit</button></form></section>
<section data-node-panel="background" hidden>${row('Keeps serving when the app is closed','Closing the app leaves the node running with its notification. To stop everything, use Stop node in Status or in the notification.','')}${row('Run without battery limits','After a long time with the screen off, Android can cut the node off the network, so LAN clients cannot reach it. Allowing it keeps the node reachable and uses more battery.','<div class="page-actions"><strong id="node-battery-state">—</strong><button class="secondary" type="button" id="node-battery">Allow</button></div>')}</section>
<section data-node-panel="skills" hidden><p class="muted">Enabled skills are available to the model in every chat.</p><div id="skills-editor"></div></section>
${mcp.markup()}<p id="node-status" role="status"></p></section></div>`;
}

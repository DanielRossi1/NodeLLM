import * as api from './api.js';
import { pollTimer } from './poll-backoff.js';
import * as skills from './skills-editor.js';
import * as approvals from './tool-approvals.js';
import * as mcp from './mcp-ui.js';
import * as inferenceDevice from './inference-device.js';
import { toggleSwitch } from './toggle-switch.js';
import { confirmAction } from './confirm-dialog.js';

let section = 'network';
const busyStates = new Set(['IMPORTING', 'LOADING']);
const taskText = task => ({ IMPORTING: task.message, LOADING: task.message, FAILED: `Last operation failed: ${task.message}`, READY: task.message })[task.state] || '';

export function bind() {
  let active = true, state = null, lastTask = '', revision = 0;
  const client = api.sessionClient();
  const field = id => document.getElementById(id);
  const status = message => { if (active) field('node-status').textContent = message; };
  const dirty = new Set();
  field('node-compaction-slot').replaceWith(toggleSwitch({ id: 'node-compaction', label: 'Compact older turns into a summary when rolling drops them (extra model call, off by default)' }));
  const show = () => {
    document.querySelectorAll('[data-node-panel]').forEach(panel => panel.hidden = panel.dataset.nodePanel !== section);
    document.querySelectorAll('[data-node-section]').forEach(button => button.setAttribute('aria-pressed', String(button.dataset.nodeSection === section)));
  };
  document.querySelectorAll('[data-node-section]').forEach(button => button.onclick = () => { section = button.dataset.nodeSection; show(); });
  show();
  const cleanupSkills = skills.bind(), cleanupApprovals = approvals.bind(), cleanupMcp = mcp.bind(client);
  const paintDevice = inferenceDevice.bind((method, path, body, done) => send(method, path, body, done));
  for (const [form, inputs] of [['port-form', ['node-port']], ['model-limit-form', ['node-model-limit']], ['parallel-form', ['node-parallel']], ['harness-form', ['node-harness', 'node-compaction']]])
    inputs.forEach(id => field(id).addEventListener('input', () => dirty.add(form)));

  async function send(method, path, body, done) {
    try {
      await client(path, { method, body: JSON.stringify(body) });
      if (!active) return false;
      status(done); await refresh(); return true;
    } catch (error) { status(error.message); return false; }
  }
  const submit = (form, path, body, done) => field(form).onsubmit = async event => {
    event.preventDefault();
    const button = event.currentTarget.querySelector('[type=submit]'); button.disabled = true;
    if (await send('PUT', path, body(), done)) dirty.delete(form);
    if (active) button.disabled = false;
  };
  submit('port-form', '/api/admin/port', () => ({ port: Number(field('node-port').value) }), 'Port saved. It will be used the next time the service starts.');
  submit('model-limit-form', '/api/admin/model-limit', () => ({ maximumBytes:Number(field('node-model-limit').value) * 2**20 }), 'Limit saved.');
  submit('parallel-form', '/api/admin/parallel', () => ({ parallelRequests: Number(field('node-parallel').value) }), 'Saved. A loaded model reloads with the new lanes.');
  field('hub-form').onsubmit = async event => { event.preventDefault(); const secret = field('node-hub-key').value.trim(); if (!secret) { status('Paste a token before saving it.'); return; } if (await send('PUT','/api/admin/huggingface-key',{secret},'Token saved.')) field('node-hub-key').value = ''; };
  field('harness-form').onsubmit = async event => {
    event.preventDefault(); const button = event.currentTarget.querySelector('[type=submit]'); button.disabled = true;
    const prompt = field('node-harness').value;
    if (!prompt.trim()) { status('The general system prompt cannot be blank. Use Reset to factory prompt instead.'); button.disabled = false; return; }
    if (await send('PUT', '/api/admin/harness-prompt', { prompt }, 'System prompt saved.')) {
      if (await send('PUT', '/api/admin/compaction', { enabled: field('node-compaction').checked }, 'Settings saved.')) dirty.delete('harness-form');
    }
    if (active) button.disabled = false;
  };
  field('node-harness-reset').onclick = () => { if (state?.harnessDefault) send('PUT', '/api/admin/harness-prompt', { prompt: state.harnessDefault }, 'Factory system prompt restored.'); };
  field('node-battery').onclick = () => send('POST','/api/admin/node/background',{},'Android asks you to confirm. The state updates when you come back.');
  field('app-update-check').onclick = () => send('POST', '/api/admin/app-update/check', {}, 'Checking GitHub for a new release.');
  field('app-update-start').onclick = () => send('POST', '/api/admin/app-update/start', {}, 'Update started: download, verify, then confirm in the system installer.');
  field('node-hub-remove').onclick = async () => { if (await confirmAction({ title: 'Remove Hugging Face token?', text: 'Remove the Hugging Face token?', confirmLabel: 'Remove' })) send('PUT','/api/admin/huggingface-key',{secret:''},'Token removed.'); };
  field('search-form').onsubmit = async event => {
    event.preventDefault();
    const secret = field('node-search-key').value.trim();
    if (!secret) { status('Paste a key before saving it, or use Remove key.'); return; }
    if (await send('PUT', '/api/admin/search-key', { secret }, 'Search key saved.')) field('node-search-key').value = '';
  };
  field('node-search-remove').onclick = async () => {
    if (await confirmAction({ title: 'Remove Brave Search key?', text: 'Remove the Brave Search key? Search will use DuckDuckGo instead.', confirmLabel: 'Remove' }))
      send('PUT', '/api/admin/search-key', { secret: '' }, 'Search key removed.');
  };

  document.querySelectorAll('[data-choice]').forEach(button => button.onclick = () => {
    const [kind, id] = button.dataset.choice.split(':');
    if (kind === 'endpoint') send('PUT', `/api/admin/priorities/${id}`, { level: button.dataset.value }, 'Priority saved.');
    else send('PUT', `/api/admin/tool-policy/${id}`, { decision: button.dataset.value }, 'Permission saved.');
  });

  function paint(tools) {
    paintDevice(state);
    field('node-fingerprint').textContent = state.fingerprint || 'Certificate is not available yet';
    const updateState = field('app-update-state');
    if (updateState) updateState.textContent = state.updateAvailableVersion
      ? `Version ${state.updateAvailableVersion} available (${state.updateState || 'available'}${state.updateState === 'downloading' ? ` ${state.updateProgress || 0}%` : ''}).`
      : `Up to date (${state.appVersion || '—'}).`;
    const updateStart = field('app-update-start'); if (updateStart) updateStart.disabled = !state.updateAvailableVersion || ['checking', 'downloading', 'installing'].includes(state.updateState);
    field('node-battery-state').textContent = state.batteryUnrestricted ? 'Allowed' : 'Limited by Android'; field('node-battery').hidden = !!state.batteryUnrestricted;
    field('node-port-note').textContent = state.listeningPort && state.listeningPort !== state.port
      ? `Listening on port ${state.listeningPort}. Port ${state.port} will be used the next time the service starts.`
      : 'Applied the next time the service starts. The node never chooses a random port.';
    if (!dirty.has('port-form')) field('node-port').value = state.port;
    if (!dirty.has('model-limit-form')) field('node-model-limit').value = state.maximumModelBytes / 2**20;
    if (!dirty.has('parallel-form')) field('node-parallel').value = state.parallelRequests ?? 1;
    if (!dirty.has('harness-form')) { field('node-harness').value = state.harnessPrompt || ''; field('node-compaction').checked = !!state.compactionEnabled; }
    field('node-parallel-note').textContent = state.parallelReason || (state.parallelLanes > 1
      ? `${state.parallelLanes} client requests are answered together; the phone keeps its own lane and never waits for them to finish.`
      : 'Client requests answered together. 1 answers one request at a time.');
    field('node-hub-state').textContent = state.huggingFaceConfigured ? 'Token encrypted on the phone. Paste a new token to replace it.' : 'Optional for public models; required for private or gated repositories.';
    field('node-hub-remove').disabled = !state.huggingFaceConfigured;
    field('node-search-state').textContent = state.searchConfigured ? 'Key configured and encrypted on the phone. Paste a new key to replace it.' : 'DuckDuckGo search is available without a key. Add a Brave key to use Brave Search instead.';
    field('node-search-remove').disabled = !state.searchConfigured;
    document.querySelectorAll('[data-choice]').forEach(button => {
      const [kind, id] = button.dataset.choice.split(':');
      const value = kind === 'endpoint' ? state.endpoints[id] : state.toolRules[id] || 'DENY';
      button.setAttribute('aria-pressed', String(button.dataset.value === value));
    });
    document.querySelectorAll('[data-tool-ready]').forEach(element => {
      const tool = tools.find(item => item.id === element.dataset.toolReady);
      element.textContent = tool ? tool.ready ? 'Executor ready.' : tool.reason : 'Executor is not available yet.';
    });
  }
  const poll = pollTimer(() => refresh());
  async function refresh() {
    poll.clear();
    if (!active) return;
    // A reply that was overtaken by a newer refresh (a save, a poll started later) describes older state and must not repaint it.
    const captured = ++revision;
    try {
      const [node, catalog] = await Promise.all([client('/api/admin/node'), client('/api/tools')]);
      if (!active || captured !== revision) return;
      state = node; paint(catalog.tools);
      const task = node.modelTask || {};
      // Import/reload results replace toasts: report each change of the model task once.
      if (`${task.state}:${task.message}` !== lastTask) { if (lastTask && taskText(task)) status(taskText(task)); lastTask = `${task.state}:${task.message}`; }
    } catch (error) { if (captured === revision) status(error.message); }
    if (active && captured === revision) poll.arm(state && busyStates.has(state.modelTask?.state) ? 1000 : 5000);
  }
  const updated = () => refresh();
  window.addEventListener('nodellm:updated', updated);
  refresh();
  return () => { cleanupSkills(); cleanupApprovals(); cleanupMcp(); active = false; poll.dispose(); window.removeEventListener('nodellm:updated', updated); };
}

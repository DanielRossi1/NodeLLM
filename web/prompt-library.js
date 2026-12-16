// Personal prompt library in the Profile. Texts and titles are data: always rendered with textContent.
import { confirmAction } from './confirm-dialog.js';
import * as api from './api.js';
const efforts = { '': 'Use profile setting', auto: 'Auto', low: 'Low', medium: 'Medium', high: 'High' };
const visible = ['temperature', 'maximumTokens', 'thinkingEffort'];
// Second panel of the Personalization section: the Profile keeps its four standard sections.
export const markup = () => `<div class="settings-sheet" data-preference-panel="personalization" hidden><h2>Saved prompts</h2>
<p class="muted small">Reusable text with optional parameters. Only you can see it. "Use in chat" adds a draft without sending it.</p>
<form id="prompt-form"><label for="prompt-title">Title</label><input id="prompt-title" maxlength="80" required>
<label for="prompt-text">Text</label><textarea id="prompt-text" rows="5" maxlength="8000" required></textarea>
<details class="prompt-parameters"><summary>Optional parameters</summary>
<label for="prompt-temperature">Temperature (0–2)</label><input id="prompt-temperature" type="number" min="0" max="2" step="0.1" placeholder="Model default">
<label for="prompt-maximum">Maximum output tokens</label><input id="prompt-maximum" type="number" min="1" max="2048" placeholder="Default">
<label for="prompt-effort">Thinking effort</label><select id="prompt-effort">${Object.entries(efforts).map(([value, label]) => `<option value="${value}">${label}</option>`).join('')}</select></details>
<div class="page-actions"><button class="primary" type="submit" id="prompt-save">Save prompt</button><button class="secondary" type="button" id="prompt-cancel" hidden>Cancel edit</button></div></form>
<div id="prompt-list" class="admin-list"></div></div>`;

const node = (tag, text, className) => { const element = document.createElement(tag); element.textContent = text; if (className) element.className = className; return element; };

/** One saved prompt; [actions] = { use, edit, remove }, each receiving the item. */
export function card(item, actions) {
  const row = node('article', '', 'admin-item prompt-item');
  row.append(node('h3', item.title), node('p', item.text.length > 160 ? `${item.text.slice(0, 160)}…` : item.text, 'small muted'));
  const settings = item.parameters || {};
  const summary = [settings.temperature !== undefined && `temperature ${settings.temperature}`, settings.maximumTokens && `${settings.maximumTokens} token`,
    settings.thinkingEffort && `effort ${(efforts[settings.thinkingEffort] || settings.thinkingEffort).toLowerCase()}`,
    ...Object.keys(settings).filter(key => !visible.includes(key)).map(key => `${key} ${settings[key]}`)].filter(Boolean).join(' · ');
  if (summary) row.append(node('p', `Preset: ${summary}`, 'small'));
  const bar = node('div', '', 'page-actions');
  const button = (label, handler, kind = 'secondary') => { const element = node('button', label, kind); element.type = 'button'; element.onclick = () => handler(item); bar.append(element); };
  if (actions.use) button('Use in chat', actions.use, 'primary');
  button('Edit', actions.edit); button('Delete', actions.remove, 'secondary danger');
  row.append(bar);
  return row;
}

/** Editor fields replace only themselves: other supported parameters set through the API are kept. */
export function mergeParameters(base, fields) {
  const merged = { ...(base || {}) };
  for (const key of visible) delete merged[key];
  if (fields.temperature !== '') merged.temperature = Number(fields.temperature);
  if (fields.maximumTokens !== '') merged.maximumTokens = Number(fields.maximumTokens);
  if (fields.thinkingEffort) merged.thinkingEffort = fields.thinkingEffort;
  return Object.keys(merged).length ? merged : undefined;
}

/** Hands the literal text to the chat, which owns navigation and the draft (never sent automatically). */
export function use(item) {
  window.dispatchEvent(new CustomEvent('nodellm:use-prompt', { detail: { text: item.text, presetId: item.parameters ? item.id : null } }));
}

export function bind(client, status) {
  let active = true, editing = null, editingParameters = null;
  // Sign-out or another key: a late reply of the previous user is not shown; the page is rebuilt for the next user.
  const unregister = api.onUserReset(() => { active = false; editing = null; editingParameters = null; });
  const field = id => document.getElementById(id);
  const reset = () => { editing = null; editingParameters = null; field('prompt-form').reset(); field('prompt-save').textContent = 'Save prompt'; field('prompt-cancel').hidden = true; };
  const parameters = () => mergeParameters(editingParameters, { temperature: field('prompt-temperature').value,
    maximumTokens: field('prompt-maximum').value, thinkingEffort: field('prompt-effort').value });
  field('prompt-cancel').onclick = reset;
  field('prompt-form').onsubmit = async event => {
    event.preventDefault();
    const body = { title: field('prompt-title').value.trim(), text: field('prompt-text').value, ...(parameters() ? { parameters: parameters() } : {}) };
    try { await client(editing ? `/api/prompts/${editing}` : '/api/prompts', { method: editing ? 'PUT' : 'POST', body: JSON.stringify(body) }); if (!active) return; reset(); status('Prompt saved.'); await refresh(); }
    catch (error) { status(error.message); }
  };
  async function refresh() {
    try {
      const result = await client('/api/prompts'); if (!active) return;
      const list = field('prompt-list'); list.replaceChildren();
      if (!result.prompts.length) list.append(node('p', 'No saved prompts. Write one above.', 'muted'));
      // The chat announces its draft hook; until then prompts are only stored and edited here.
      const actions = { use: window.nodellmDraftReady === true ? use : null, edit(item) {
        const settings = item.parameters || {}; editing = item.id; editingParameters = item.parameters || null; field('prompt-title').value = item.title; field('prompt-text').value = item.text;
        field('prompt-temperature').value = settings.temperature ?? ''; field('prompt-maximum').value = settings.maximumTokens ?? ''; field('prompt-effort').value = settings.thinkingEffort || '';
        field('prompt-save').textContent = 'Save changes'; field('prompt-cancel').hidden = false; field('prompt-title').focus();
      }, async remove(item) {
        if (!await confirmAction({ title: 'Delete this prompt?', text: `Delete "${item.title}"?` })) return;
        try { await client(`/api/prompts/${item.id}`, { method: 'DELETE' }); if (active) { status('Prompt deleted.'); await refresh(); } } catch (error) { status(error.message); }
      } };
      result.prompts.forEach(item => list.append(card(item, actions)));
    } catch (error) { status(error.message); }
  }
  refresh();
  return () => { active = false; unregister(); };
}

import * as api from './api.js';
import { confirmAction } from './confirm-dialog.js';
import { toggleSwitch } from './toggle-switch.js';
// Skills page: your own guides. Texts are data: textContent only.
const origin = { shared: 'Shared by the node', own: 'Yours' };
const node = (tag, text, className) => { const element = document.createElement(tag); element.textContent = text; if (className) element.className = className; return element; };
let focusName = null;
// Sign-out or another key: the skill chosen for the previous user is not focused for the next one.
api.onUserReset(() => { focusName = null; });
/** The next Skills page opens with this guide scrolled into view (from the + menu sheet); null: the list. */
export const focus = name => { focusName = name; };
const button = (label, onClick, kind = 'secondary') => { const element = node('button', label, kind); element.type = 'button'; element.onclick = onClick; return element; };

export const markup = () => `<section id="skills-library" class="skills-library"><p class="muted small">Your guides the model reads when a task matches. Skills never grant permissions.</p>
<div class="page-actions"><button class="primary" type="button" id="skill-new">New skill</button><button class="secondary" type="button" id="skills-reload">Refresh</button></div>
<p id="skills-status" class="small" role="status"></p>
<form id="skill-editor" class="skill-editor" hidden><h2 id="skill-editor-title">New skill</h2>
<label for="skill-name">Name</label><input id="skill-name" maxlength="48" pattern="[a-z][a-z0-9-]{1,47}" placeholder="for-example-budget" required>
<label for="skill-description">Description (one line)</label><input id="skill-description" maxlength="300" required>
<label for="skill-content">Instructions</label><textarea id="skill-content" rows="10" maxlength="16384" required></textarea>
<div class="page-actions"><button class="primary" type="submit">Save skill</button><button class="secondary" type="button" id="skill-cancel">Cancel</button></div></form>
<div id="skills-list" class="admin-list"></div></section>`;

export function bind() {
  let active = true, revision = 0, catalog = [], off = new Set(), editing = null;
  const unregister = api.onUserReset(() => { active = false; revision++; catalog = []; off = new Set(); editing = null; });
  const client = api.sessionClient();
  const field = id => document.querySelector(`#${id}`);
  const status = text => { if (active) field('skills-status').textContent = text; };
  const form = () => field('skill-editor');
  const closeEditor = () => { editing = null; form().hidden = true; form().reset(); };
  // kind: 'new' (own skill) or 'edit' (own skill, name fixed).
  const openEditor = (kind, skill) => {
    editing = { kind, name: skill?.name }; form().hidden = false;
    field('skill-editor-title').textContent = kind === 'new' ? 'New skill' : `Edit ${skill.name}`;
    field('skill-name').readOnly = kind !== 'new'; field('skill-name').value = skill?.name || '';
    field('skill-description').value = skill?.description || ''; field('skill-content').value = skill?.content || '';
    field('skill-name').focus();
  };
  const run = async (task, done) => { try { await task(); if (active) { status(done); await load(); } return true; } catch (error) { status(error.message); return false; } };
  async function save(event) {
    event.preventDefault(); const name = field('skill-name').value.trim();
    const body = JSON.stringify({ description: field('skill-description').value.trim(), content: field('skill-content').value.trim() });
    const path = `/api/skills/own/${encodeURIComponent(editing.kind === 'new' ? name : editing.name)}`;
    if (await run(() => client(path, { method: 'PUT', body }), 'Skill saved.') && active) closeEditor();
  }
  function setDefault(name, on) {
    const next = new Set(off); on ? next.delete(name) : next.add(name);
    run(() => client('/api/profile', { method: 'PATCH', body: JSON.stringify({ skillsOff: [...next].join(',') }) }), 'New chats updated.');
  }
  function row(skill) {
    const article = node('article', '', 'admin-item skill-item'); article.dataset.skill = skill.name;
    const title = node('h3', skill.name); const badges = node('p', origin[skill.source] || skill.source, 'small muted');
    const text = node('p', skill.description, 'skill-description');
    const toggle = toggleSwitch({ label: 'On in new chats', checked: !off.has(skill.name), onChange: checked => setDefault(skill.name, checked) });
    const details = node('details', '', 'skill-text'), summary = node('summary', 'Full text'); const pre = node('pre', 'Loading…');
    details.append(summary, pre); details.ontoggle = async () => { if (!details.open) return; try { pre.textContent = (await client(`/api/skills/${encodeURIComponent(skill.name)}`)).content; } catch (error) { pre.textContent = error.message; } };
    const bar = node('div', '', 'page-actions');
    const edit = async () => openEditor('edit', await client(`/api/skills/${encodeURIComponent(skill.name)}`));
    if (skill.source === 'own') { bar.append(button('Edit', edit), button('Delete', async () => { if (await confirmAction({ title: 'Delete this skill?', text: `Delete ${skill.name}?` })) run(() => client(`/api/skills/own/${encodeURIComponent(skill.name)}`, { method: 'DELETE' }), 'Skill deleted.'); }, 'secondary danger')); }
    article.append(title, badges, text, toggle, details, bar); return article;
  }
  async function load() {
    const captured = ++revision;
    try {
      const data = await client('/api/skills'); if (!active || captured !== revision) return;
      catalog = data.skills; off = new Set(data.defaultsOff);
      field('skills-list').replaceChildren(...catalog.map(row));
      const target = [...field('skills-list').children].find(item => item.dataset.skill === focusName); focusName = null;
      if (target) { target.classList.add('skill-focus'); target.scrollIntoView?.({ block: 'center' }); }
      if (!catalog.length) field('skills-list').append(node('p', 'No guides are available to you yet.', 'small muted'));
    } catch (error) { status(error.message); }
  }
  field('skill-new').onclick = () => openEditor('new', null);
  field('skill-cancel').onclick = closeEditor; field('skills-reload').onclick = load;
  form().onsubmit = event => save(event).catch(error => status(error.message));
  load();
  return () => { active = false; revision++; unregister(); };
}

import * as api from './api.js';
// Skills page: the guides you can use, your copies of packaged guides and your own guides. Texts are data: textContent only.
const origin = { packaged: 'Packaged', shared: 'Shared by the node', own: 'Yours' };
const node = (tag, text, className) => { const element = document.createElement(tag); element.textContent = text; if (className) element.className = className; return element; };
let focusName = null;
/** The next Skills page opens with this guide scrolled into view (from the + menu sheet); null: the list. */
export const focus = name => { focusName = name; };
const button = (label, onClick, kind = 'secondary') => { const element = node('button', label, kind); element.type = 'button'; element.onclick = onClick; return element; };

export const markup = () => `<section id="skills-library" class="skills-library"><p class="muted small">Guides the model reads when a task matches. Skills never grant permissions.
Packaged guides are in English: copy one to change it for your chats only. The original is never changed.</p>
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
  const client = api.sessionClient();
  const field = id => document.querySelector(`#${id}`);
  const status = text => { if (active) field('skills-status').textContent = text; };
  const form = () => field('skill-editor');
  const closeEditor = () => { editing = null; form().hidden = true; form().reset(); };
  // kind: 'new' (own skill), 'edit' (own skill, name fixed), 'copy' (your copy of a packaged guide, name fixed).
  const openEditor = (kind, skill) => {
    editing = { kind, name: skill?.name }; form().hidden = false;
    field('skill-editor-title').textContent = kind === 'new' ? 'New skill' : kind === 'copy' ? `Copy of ${skill.name}` : `Edit ${skill.name}`;
    field('skill-name').readOnly = kind !== 'new'; field('skill-name').value = skill?.name || '';
    field('skill-description').value = skill?.description || ''; field('skill-content').value = skill?.content || '';
    field('skill-name').focus();
  };
  const run = async (task, done) => { try { await task(); if (active) { status(done); await load(); } return true; } catch (error) { status(error.message); return false; } };
  async function save(event) {
    event.preventDefault(); const name = field('skill-name').value.trim();
    const body = JSON.stringify({ description: field('skill-description').value.trim(), content: field('skill-content').value.trim() });
    const path = editing.kind === 'copy' ? `/api/skills/custom/${editing.name}` : `/api/skills/own/${editing.kind === 'new' ? name : editing.name}`;
    if (await run(() => client(path, { method: 'PUT', body }), editing.kind === 'copy' ? 'Copy saved. It replaces the packaged guide for your chats.' : 'Skill saved.') && active) closeEditor();
  }
  function setDefault(name, on) {
    const next = new Set(off); on ? next.delete(name) : next.add(name);
    run(() => client('/api/profile', { method: 'PATCH', body: JSON.stringify({ skillsOff: [...next].join(',') }) }), 'New chats updated.');
  }
  function row(skill) {
    const article = node('article', '', 'admin-item skill-item'); article.dataset.skill = skill.name;
    const title = node('h3', skill.name); const badges = node('p', [origin[skill.source] || skill.source, skill.customized ? 'Your copy' : ''].filter(Boolean).join(' · '), 'small muted');
    const text = node('p', skill.description, 'skill-description');
    const label = node('label', '', 'skill-default'), box = node('input'); box.type = 'checkbox'; box.checked = !off.has(skill.name);
    box.onchange = () => setDefault(skill.name, box.checked); label.append(box, node('span', 'On in new chats'));
    const details = node('details', '', 'skill-text'), summary = node('summary', 'Full text'); const pre = node('pre', 'Loading…');
    details.append(summary, pre); details.ontoggle = async () => { if (!details.open) return; try { pre.textContent = (await client(`/api/skills/${skill.name}`)).content; } catch (error) { pre.textContent = error.message; } };
    const bar = node('div', '', 'page-actions');
    const copy = async () => openEditor('copy', await client(`/api/skills/${skill.name}`));
    const edit = async () => openEditor('edit', await client(`/api/skills/${skill.name}`));
    if (skill.source === 'packaged') { bar.append(button(skill.customized ? 'Edit your copy' : 'Customize', copy)); if (skill.customized) bar.append(button('Reset to default', () => run(() => client(`/api/skills/custom/${skill.name}`, { method: 'DELETE' }), 'Reset to the packaged guide.'))); }
    if (skill.source === 'own') { bar.append(button('Edit', edit), button('Delete', () => window.confirm(`Delete ${skill.name}?`) && run(() => client(`/api/skills/own/${skill.name}`, { method: 'DELETE' }), 'Skill deleted.'), 'secondary danger')); }
    article.append(title, badges, text, label, details, bar); return article;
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
  return () => { active = false; revision++; };
}

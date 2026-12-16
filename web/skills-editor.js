import * as api from './api.js';
import * as nodeSkills from './node-skills-ui.js';
import { confirmAction } from './confirm-dialog.js';
import { toggleSwitch } from './toggle-switch.js';
const create = (tag,text) => { const node = document.createElement(tag); if (text != null) node.textContent = text; return node; };
export function bind() {
  let active = true, editing = null, revision = 0;
  const root = document.querySelector('#skills-editor'), client = api.sessionClient();
  root.innerHTML = `<div class="page-actions"><button id="skills-refresh" class="secondary" type="button">Refresh skills</button></div><div id="skill-list"></div><form id="skill-form"><h3 id="skill-title">Add skill</h3><label for="skill-name">Name</label><input id="skill-name" maxlength="64" required><label for="skill-source">Source</label><input id="skill-source" maxlength="256" required placeholder="Author or source URL"><label for="skill-content">Instructions</label><textarea id="skill-content" maxlength="1536" rows="6" required></textarea><div id="skill-enabled-slot"></div><p class="muted small">Enabled skills share a 1536-character limit. Tool permissions are controlled by the node.</p><div class="page-actions"><button class="primary" type="submit">Save skill</button><button id="skill-reset" class="secondary" type="button" hidden>Cancel edit</button></div><p id="skill-status" role="status"></p></form>`;
  const field = id => root.querySelector(`#${id}`), status = text => { if (active) field('skill-status').textContent = text; };
  field('skill-enabled-slot').replaceWith(toggleSwitch({ id: 'skill-enabled', label: 'Available to the model', checked: true }));
  const reset = () => { editing = null; field('skill-form').reset(); field('skill-enabled').checked = true; field('skill-title').textContent = 'Add skill'; field('skill-reset').hidden = true; };
  field('skill-reset').onclick = reset;
  field('skills-refresh').onclick = () => refresh();
  async function refresh() {
    if (!active) return;
    const captured = ++revision; field('skills-refresh').disabled = true;
    try {
      const result = await client('/api/admin/skills'); if (!active || captured !== revision) return;
      const list = field('skill-list'); list.replaceChildren();
      nodeSkills.append(list, result.builtinSkills || [], client, { active: () => active, status,
        refresh: async () => { await refresh(); if (active) field('skills-refresh').focus(); } });
      list.append(create('h3','Custom guides'));
      if (!result.skills.length) list.append(create('p','No custom guides. Node guides are available independently.'));
      for (const skill of result.skills) {
        const row = create('section'); row.className = 'model-entry'; row.append(create('h3',skill.name),create('p',`${skill.enabled ? 'Enabled' : 'Disabled'} · ${skill.source}`));
        const details = create('details'); details.append(create('summary','Source and content'),create('p',`SHA-256: ${skill.sha256}`),create('pre',skill.content)); row.append(details);
        const edit = create('button','Edit'); edit.className = 'secondary'; edit.onclick = () => { editing = skill.id; field('skill-title').textContent = 'Edit skill'; field('skill-name').value = skill.name; field('skill-source').value = skill.source; field('skill-content').value = skill.content; field('skill-enabled').checked = skill.enabled; field('skill-reset').hidden = false; field('skill-name').focus(); };
        const remove = create('button','Delete'); remove.className = 'secondary'; remove.onclick = async () => { if (!await confirmAction({ title: 'Delete this skill?', text: `Delete skill ${skill.name}?` })) return; try { await client(`/api/admin/skills/${skill.id}`,{method:'DELETE'}); if (active) { if (editing === skill.id) reset(); await refresh(); } } catch(error) { status(error.message); } };
        const actions = create('div'); actions.className = 'page-actions'; actions.append(edit,remove); row.append(actions); list.append(row);
      }
    } catch(error) { if (captured === revision) status(error.message); }
    finally { if (active && captured === revision) field('skills-refresh').disabled = false; }
  }
  field('skill-form').onsubmit = async event => {
    event.preventDefault(); const submit = event.currentTarget.querySelector('[type=submit]'); submit.disabled = true;
    try {
      await client(editing ? `/api/admin/skills/${editing}` : '/api/admin/skills',{method:editing ? 'PUT' : 'POST',body:JSON.stringify({name:field('skill-name').value.trim(),source:field('skill-source').value.trim(),content:field('skill-content').value,enabled:field('skill-enabled').checked})});
      if (active) { reset(); status('Skill saved.'); await refresh(); }
    } catch(error) { status(error.message); } finally { if (active) submit.disabled = false; }
  };
  refresh(); return () => { active = false; revision++; };
}

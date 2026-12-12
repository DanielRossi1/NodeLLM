// Read-only viewing of node guides; model-created guides alone can be removed.
import { element, button } from './settings-ui.js';
import { confirmAction } from './confirm-dialog.js';

export function append(root, skills, client, { active, status, refresh }) {
  if (!skills.length) return;
  root.append(element('h3', 'Node guides'), element('p', 'Read these guides before using or removing them. Guides never grant tool permissions.'));
  for (const skill of skills) {
    const row = element('section', null, 'model-entry'), actions = element('div', null, 'page-actions');
    const source = skill.source === 'packaged' ? 'Installed with the app' : skill.source === 'model' ? 'Created by the model' : 'Origin unavailable';
    row.append(element('h3', skill.name), element('p', source, 'small muted'), element('p', skill.description));
    const content = element('pre'); content.hidden = true;
    let loading = false, removing = false, expanded = false;
    const current = () => active() && row.isConnected;
    const path = `/api/admin/skills/node/${encodeURIComponent(skill.name)}`;
    const owner = typeof skill.owner === 'string' && skill.owner ? skill.owner : null;
    const removePath = owner === null ? null : `/api/admin/skills/node/${encodeURIComponent(owner)}/${encodeURIComponent(skill.name)}`;
    const view = button('View', async () => {
      if (!current() || loading || removing) return;
      if (expanded) { expanded = false; content.hidden = true; view.textContent = 'View'; view.setAttribute('aria-expanded', 'false'); view.setAttribute('aria-label', `View guide ${skill.name}`); return; }
      loading = true; view.disabled = true;
      try {
        const result = await client(path);
        if (!current()) return;
        if (typeof result.content !== 'string') throw Error('The node did not return the guide text.');
        content.textContent = result.content; content.hidden = false; expanded = true;
        view.textContent = 'Hide'; view.setAttribute('aria-expanded', 'true'); view.setAttribute('aria-label', `Hide guide ${skill.name}`); status(`${skill.name} opened.`);
      } catch (error) { if (current()) status(error.message); }
      finally { loading = false; if (current()) view.disabled = removing; }
    });
    view.setAttribute('aria-expanded', 'false'); view.setAttribute('aria-label', `View guide ${skill.name}`);
    actions.append(view);
    if (skill.source === 'model' && owner !== null) {
      const remove = button('Delete', async () => {
        if (!current() || removing || !await confirmAction({ title: 'Delete this guide?', text: `Delete guide “${skill.name}”? Saved chats stay unchanged.` })) return;
        removing = true; remove.disabled = true; view.disabled = true;
        try {
          await client(removePath, { method: 'DELETE' });
          if (current()) { status('Guide deleted.'); await refresh(); }
        } catch (error) { if (current()) status(`${error.message} Refresh skills to check whether removal completed.`); }
        finally { removing = false; if (current()) { remove.disabled = false; view.disabled = loading; } }
      });
      remove.setAttribute('aria-label', `Delete guide ${skill.name}`); actions.append(remove);
    }
    row.append(actions, content); root.append(row);
  }
}

// Deleted files whose last text is still in the history. Restore puts that text back as the newest version; View history reuses the history panel.
import { historyPanel, historyUnavailable, restoreVersion, whenOf } from './file-history.js';
import { confirmAction } from './confirm-dialog.js';
const element = (tag, text, className) => { const node = document.createElement(tag); if (text != null) node.textContent = text; if (className) node.className = className; return node; };
const base = projectId => `/api/projects/${encodeURIComponent(projectId)}/files`;

/** Paths with no current file but a retained text, with the newest retained version of each. */
export async function listDeleted(client, projectId) {
  const data = await client(`${base(projectId)}/deleted`);
  return Array.isArray(data.files) ? data.files : [];
}

/** The "Deleted files" section under the Files list. [changed] reloads the Files view after a restore. */
export function deletedSection({ client, projectId, notify, changed = () => {} }) {
  const section = element('section', null, 'work-files-deleted');
  const heading = element('h3', 'Deleted files'), intro = element('p', 'Each file keeps its last text in the history. Restoring puts it back as a new version.', 'small muted');
  const list = element('div', null, 'work-file-list'), status = element('p', null, 'small file-viewer-status');
  status.setAttribute('role', 'status');
  section.append(heading, intro, list, status);
  const fail = error => { status.textContent = historyUnavailable(error) ? 'Deleted files are not available on this node yet.' : error.message; };
  const home = () => section.replaceChildren(heading, intro, list, status);
  function row(file) {
    const item = element('div', null, 'file-history-row');
    const text = element('span', null, 'file-card-text');
    text.append(element('strong', file.path), element('small', `Last text: version ${file.version}, ${whenOf(file.at)}, ${file.bytes || 0} bytes`));
    const restore = element('button', 'Restore', 'primary'), history = element('button', 'View history', 'secondary');
    restore.type = history.type = 'button';
    restore.setAttribute('aria-label', `Restore ${file.path}`); history.setAttribute('aria-label', `View history of ${file.path}`);
    restore.onclick = async () => {
      if (!await confirmAction({ title: 'Restore this file?', text: `Restore ${file.path} from its last text before deletion? It becomes the newest version.`, confirmLabel: 'Restore', danger: false })) return;
      restore.disabled = true;
      try { await restoreVersion(client, projectId, file.path, file.version); notify?.(`${file.path} restored`); changed(); }
      catch (error) { restore.disabled = false; fail(error); }
    };
    history.onclick = () => section.replaceChildren(historyPanel({ client, projectId, path: file.path, notify, onBack: () => { home(); load(); }, onRestored: () => changed() }));
    item.append(text, restore, history);
    return item;
  }
  async function load() {
    status.textContent = '';
    list.replaceChildren(element('p', 'Loading deleted files…', 'muted'));
    try {
      const files = await listDeleted(client, projectId);
      list.replaceChildren(...(files.length ? files.map(row) : [element('p', 'No deleted files are kept in the history.', 'muted')]));
    } catch (error) { fail(error); list.replaceChildren(); }
  }
  load();
  return section;
}

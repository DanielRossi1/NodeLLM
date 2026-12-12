// Version history of one project file: list, read-only view of a version, and restore as the newest version.
// A node without the history route answers 404; that is shown as unavailable, not as a failed file.
import { confirmAction } from './confirm-dialog.js';
const base = projectId => `/api/projects/${projectId}/files`;
const element = (tag, className, text) => { const node = document.createElement(tag); if (className) node.className = className; if (text != null) node.textContent = text; return node; };
export const historyUnavailable = error => error?.status === 404;

export async function listVersions(client, projectId, path) {
  const data = await client(`${base(projectId)}/history?path=${encodeURIComponent(path)}`);
  return Array.isArray(data.versions) ? data.versions : [];
}
export async function readVersion(client, projectId, path, version) {
  return (await client(`${base(projectId)}/version?path=${encodeURIComponent(path)}&version=${version}`)).content;
}
export const restoreVersion = (client, projectId, path, version) =>
  client(`${base(projectId)}/restore`, { method: 'POST', body: JSON.stringify({ path, version }) });

/** Readable time for a version record: ISO text, or a number of seconds or milliseconds since the epoch. */
export function whenOf(at) {
  const date = typeof at === 'number' ? new Date(at > 1e12 ? at : at * 1000) : new Date(at);
  return Number.isNaN(date.getTime()) ? String(at) : date.toLocaleString('en', { dateStyle: 'medium', timeStyle: 'short' });
}

/** History panel for [path]. [onBack] returns to the editor; [onRestored] reopens the file after a restore. */
export function historyPanel({ client, projectId, path, onBack, onRestored, notify }) {
  const section = element('section', 'file-history'), header = element('header', 'file-viewer-bar');
  const back = element('button', 'secondary', 'Back'), title = element('div', 'file-viewer-title');
  back.type = 'button'; back.onclick = () => onBack();
  title.append(element('h2', null, 'Version history'), element('p', 'small muted', path));
  header.append(back, title);
  const body = element('div', 'file-viewer-body'), status = element('p', 'small file-viewer-status');
  status.setAttribute('role', 'status');
  section.append(header, body, status);
  const fail = error => { status.textContent = historyUnavailable(error) ? 'Version history is not available on this node yet.' : error.message; };
  const restore = async version => {
    if (!await confirmAction({ title: 'Restore this version?', text: `Restore version ${version} of ${path} as the newest version?`, confirmLabel: 'Restore', danger: false })) return;
    try { await restoreVersion(client, projectId, path, version); notify?.(`${path} restored to version ${version}`); onRestored(); }
    catch (error) { fail(error); }
  };
  async function showVersion(version) {
    body.replaceChildren(element('p', 'muted', 'Loading version…'));
    try {
      const content = await readVersion(client, projectId, path, version.version);
      const restoreButton = element('button', 'primary', `Restore version ${version.version}`), list = element('button', 'secondary', 'All versions');
      restoreButton.type = list.type = 'button';
      restoreButton.onclick = () => restore(version.version); list.onclick = () => showList();
      body.replaceChildren(element('p', 'small muted', `Version ${version.version}, ${whenOf(version.at)}`), restoreButton, list, element('pre', 'file-viewer-source', content));
    } catch (error) { fail(error); body.replaceChildren(); }
  }
  async function showList() {
    body.replaceChildren(element('p', 'muted', 'Loading versions…'));
    try {
      const versions = await listVersions(client, projectId, path);
      if (!versions.length) { body.replaceChildren(element('p', 'muted', 'No earlier versions yet.')); return; }
      const rows = versions.map(version => {
        const row = element('div', 'file-history-row');
        const text = element('span', 'file-card-text', null);
        text.append(element('strong', null, `Version ${version.version}`), element('small', null, `${whenOf(version.at)}, ${version.bytes || 0} bytes, ${version.author || 'user'}`));
        const view = element('button', 'secondary', 'View'); view.type = 'button'; view.onclick = () => showVersion(version);
        row.append(text, view); return row;
      });
      body.replaceChildren(...rows);
    } catch (error) { fail(error); body.replaceChildren(); }
  }
  showList();
  return section;
}

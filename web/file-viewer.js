import { render as markdown } from './message-markdown.js';
import * as execution from './work-run.js';
import { register as registerBack } from './back-navigation.js';
import { createCodeView, highlightedNodes } from './code-view.js';
import { createFindBar } from './code-find.js';
import { historyPanel } from './file-history.js';
import { viewerBar, element, button } from './file-viewer-bar.js';
import { languageOf } from './code-languages.js';
import { extension } from './file-kind.js';
import { sandboxLanguages, runLanguageFor } from './sandbox-languages.js';
import { confirmAction } from './confirm-dialog.js';
export { kind } from './file-kind.js';
// One project file at a time, opened over the conversation: read first, edit on request, like an assistant's file panel.
let state = null, runtime = null, returnFocus = null, epoch = 0, unregisterBack = () => {}, releaseBackground = () => {};
export const busy = execution.busy;
export const dirty = () => !!state?.editing && state.draft !== state.content;
/** The viewer is modal (aria-modal): everything behind it becomes inert, so keyboard focus and screen readers stay inside. Dialogs are left alone: a confirmation opened over the viewer is in the top layer. Returns the undo. */
function isolateBackground(except) {
  const held = [...document.body.children].filter(node => node !== except && node.tagName !== 'DIALOG' && node.tagName !== 'SCRIPT' && !node.inert);
  held.forEach(node => { node.inert = true; });
  return () => held.forEach(node => { node.inert = false; });
}
export function clear() { releaseBackground(); releaseBackground = () => {}; epoch++; unregisterBack(); unregisterBack = () => {}; runtime?.dispose(); runtime = null; execution.clear(); state = null; document.querySelector('#file-viewer')?.remove(); }
const confirmDiscard = () => confirmAction({ title: 'Discard unsaved changes?', text: 'Discard unsaved file changes?', confirmLabel: 'Discard' });

/** Opens [path] of [project]; a null path starts a new file at [newPath]. [changed] refreshes lists after save or delete. */
export async function open(project, path, client, { notify, ask, changed = () => {}, newPath = null, initialContent = '' }) {
  if (dirty() && !await confirmDiscard()) return;
  if (busy()) throw Error('Stop or wait for the file run before opening another file.');
  const previous = state, priorDraft = state?.draft, request = ++epoch;
  // The node's language list is read alongside the file; it never fails (a fallback covers that), so it cannot block opening.
  const [data, languages] = await Promise.all([path ? client(`/api/projects/${project.id}/files/read`, { method: 'POST', body: JSON.stringify({ path }) }) : { path: newPath, content: initialContent, version: 0 }, sandboxLanguages(client)]);
  if (request !== epoch) return;
  if (state === previous && dirty() && state.draft !== priorDraft && !await confirmDiscard()) return;
  clear(); returnFocus = document.activeElement;
  const file = project.files?.find(item => item.path === data.path);
  const current = { project, path: data.path, content: data.content, draft: data.content, version: data.version, editing: !path, createdBy: file?.createdBy, pending: false };
  const runLanguage = runLanguageFor(current.path, languages);
  state = current;
  const active = () => state === current;
  const root = element('div', null, 'file-viewer'); root.id = 'file-viewer';
  root.setAttribute('role', 'dialog'); root.setAttribute('aria-modal', 'true'); root.setAttribute('aria-labelledby', 'file-viewer-name');
  const backdrop = element('div', null, 'file-viewer-backdrop'); backdrop.onclick = () => { void close(); };
  const panel = element('section', null, 'file-viewer-panel');
  root.append(backdrop, panel); document.body.append(root); releaseBackground = isolateBackground(root);
  const close = async () => { if (!active()) return; if (dirty() && !await confirmDiscard()) return; clear(); returnFocus?.focus?.(); };
  root.addEventListener('keydown', event => { if (event.key === 'Escape') { event.preventDefault(); void close(); } });
  // Android Back closes the open file first; a declined discard keeps it open and still counts as handled.
  unregisterBack(); unregisterBack = registerBack(() => { if (!active()) return false; close(); return true; });
  const status = element('p', '', 'small file-viewer-status'); status.id = 'work-file-status'; status.setAttribute('role', 'status');
  const note = message => { status.textContent = message; };
  let finder = null, code = null;
  const showFind = () => { if (!finder) return; finder.element.hidden = false; finder.refresh(); finder.focus(); };
  async function save() {
    if (!active() || current.pending) return;
    current.pending = true;
    const snapshot = current.draft, saving = panel.querySelector('#work-save');
    if (saving) saving.disabled = true;
    try {
      const saved = await client(`/api/projects/${project.id}/files/write`, { method: 'POST', body: JSON.stringify({ path: current.path, content: snapshot, expectedVersion: current.version }) });
      if (!active()) return;
      Object.assign(current, { content: snapshot, version: saved.version, editing: current.draft !== snapshot });
      // Newer typing keeps the editor and its undo history; a finished save returns to reading.
      if (current.editing) { note('Saved; newer changes are still unsaved'); if (saving) saving.disabled = false; } else { paint(); note('Saved'); }
      changed();
    } catch (error) { if (!active()) return; note(error.status === 409 ? 'This file changed elsewhere. Close it and open it again before saving.' : error.message); if (saving) saving.disabled = false; }
    finally { current.pending = false; }
  }
  async function remove() {
    if (!active() || current.pending) return;
    if (!current.version) { close(); return; }
    if (!await confirmAction({ title: 'Delete this file?', text: `Delete ${current.path}?` })) return;
    current.pending = true;
    try { await client(`/api/projects/${project.id}/files/delete`, { method: 'POST', body: JSON.stringify({ path: current.path, expectedVersion: current.version }) }); if (!active()) return; clear(); changed(); notify(`${data.path} deleted`); }
    catch (error) { if (active()) note(error.message); }
    finally { current.pending = false; }
  }
  function showHistory() {
    runtime?.dispose();
    panel.replaceChildren(historyPanel({ client, projectId: project.id, path: current.path, notify, onBack: () => paint(),
      onRestored: () => { clear(); open(project, current.path, client, { notify, ask, changed }).catch(error => notify(error.message)); } }));
  }
  const cancel = () => { if (current.pending) return; if (!current.version) { close(); return; } Object.assign(current, { draft: current.content, editing: false }); paint(); };
  const edit = () => { current.editing = true; paint(); panel.querySelector('#work-code')?.focus(); };
  const copy = async () => { try { await navigator.clipboard.writeText(current.content); note('Copied'); } catch { note('Copy is unavailable here. Select the text and copy it.'); } };
  const runFile = () => { current.ran = true; panel.querySelector('.file-viewer-run').hidden = false; return runtime.start(current.path, current.content).catch(error => note(error.message)); };
  const askAi = async () => { try { await ask(current.path, current.content); if (active()) clear(); } catch (error) { if (active()) note(error.message); } };
  function paint() {
    runtime?.dispose(); panel.replaceChildren(); finder = null; code = null;
    const { bar, closing } = viewerBar(current, { close, cancel, save, copy, edit, runFile, ask: askAi, history: showHistory, remove }, runLanguage);
    const body = element('div', null, 'file-viewer-body');
    if (current.editing) {
      const tools = element('div', null, 'file-editor-tools');
      tools.append(button('Find', showFind), button('Undo', () => code.undo()), button('Redo', () => code.redo()));
      code = createCodeView({ text: current.draft, language: languageOf(current.path), onSave: save, onFind: showFind,
        onChange: value => { current.draft = value; finder?.refresh(); note(dirty() ? 'Unsaved changes' : ''); } });
      finder = createFindBar({ view: code, onClose: () => { finder.element.hidden = true; code.focus(); } });
      finder.element.hidden = true;
      body.append(tools, finder.element, code.element);
    } else if (extension(current.path) === 'md') { const preview = element('article', null, 'file-viewer-document answer'); markdown(preview, current.content); body.append(preview); }
    else { const source = element('pre', null, 'file-viewer-source'); source.append(...highlightedNodes(current.content || ' ', languageOf(current.path))); body.append(source); }
    const run = element('div', null, 'file-viewer-run'), controls = element('div', null, 'page-actions'), output = element('pre');
    output.id = 'work-output'; output.setAttribute('role', 'log');
    for (const [id, label] of [['work-stop', 'Stop run'], ['work-allow', 'Approve run'], ['work-deny', 'Decline run']]) { const control = button(label, null); control.id = id; control.hidden = true; controls.append(control); }
    // Run output appears once the user runs the file (or a run is still going), never as a standing placeholder.
    run.append(controls, output);
    run.hidden = current.editing || !runLanguage || !(current.ran || busy());
    panel.append(bar, body, run, status); runtime = execution.bind(run, client);
    if (!current.editing) closing.focus();
  }
  paint();
  if (!path) panel.querySelector('#work-code').focus();
}

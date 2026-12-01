// Header of the file viewer: close, title with the save state, and the actions for reading or editing.
import { kind } from './file-kind.js';
export const element = (tag, text, className) => { const node = document.createElement(tag); if (text != null) node.textContent = text; if (className) node.className = className; return node; };
export const button = (label, action, className = 'secondary') => { const node = element('button', label, className); node.type = 'button'; node.onclick = action; return node; };

/** [current] is the viewer state; [handlers] supplies close, cancel, save, copy, edit, runFile, ask, history and remove.
 * [runLanguage] is the node's sandbox language for this file, or null when the file cannot run. */
export function viewerBar(current, handlers, runLanguage = null) {
  const bar = element('header', null, 'file-viewer-bar'), title = element('div', null, 'file-viewer-title');
  const name = element('h2', current.path.split('/').pop());
  name.id = 'file-viewer-name';
  const unsaved = current.editing && current.draft !== current.content;
  const meta = (current.version ? `${kind(current.path)}, version ${current.version}${current.createdBy === 'model' ? ', created by AI' : ''}` : `New ${kind(current.path).toLowerCase()}`)
    + (unsaved ? ', unsaved changes' : '');
  title.append(name, element('p', current.path.includes('/') ? `${current.path} — ${meta}` : meta, 'small muted'));
  const closing = button('✕', handlers.close, 'icon-button');
  closing.setAttribute('aria-label', 'Close file');
  const actions = element('div', null, 'file-viewer-actions');
  if (current.editing) {
    const save = button(current.version ? 'Save' : 'Create file', handlers.save, 'primary');
    save.id = 'work-save';
    actions.append(button('Cancel', handlers.cancel), save);
  } else {
    const edit = button('Edit', handlers.edit, 'primary');
    edit.id = 'work-edit';
    actions.append(button('Copy', handlers.copy), edit);
    if (runLanguage) {
      const run = button('Run', handlers.runFile); run.id = 'work-run';
      run.title = `Run ${runLanguage.label} in the sandbox`; run.setAttribute('aria-label', run.title);
      actions.append(run);
    }
    const menu = element('details', null, 'file-viewer-menu'), summary = element('summary', '⋯'), options = element('div');
    summary.setAttribute('aria-label', 'More file actions');
    options.append(button('Ask AI about this file', handlers.ask));
    if (current.version) options.append(button('Version history', handlers.history));
    options.append(button('Delete file', handlers.remove, 'danger'));
    menu.append(summary, options);
    actions.append(menu);
  }
  bar.append(closing, title, actions);
  return { bar, closing };
}

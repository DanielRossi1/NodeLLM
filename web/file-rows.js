// Rows of the file tree. Folders open and close, files open in the viewer; rename, move and delete sit in a row menu.
import { glyph, kind } from './file-kind.js';
import { confirmAction } from './confirm-dialog.js';
const element = (tag, text, className) => { const node = document.createElement(tag); if (text != null) node.textContent = text; if (className) node.className = className; return node; };
const button = (label, action, className = 'secondary') => { const node = element('button', label, className); node.type = 'button'; node.onclick = action; return node; };
const size = bytes => (bytes < 1024 ? `${bytes} bytes` : `${(bytes / 1024).toLocaleString('en', { maximumFractionDigits: 1 })} KB`);

/** File card shared by the list and the conversation: type mark, name and what the reader needs to recognise it. */
export function card(path, detail, open) {
  const node = element('button', null, 'file-card'); node.type = 'button'; node.dataset.projectPath = path; node.onclick = open;
  const mark = element('span', glyph(path), 'file-glyph'); mark.setAttribute('aria-hidden', 'true');
  const text = element('span', null, 'file-card-text');
  text.append(element('strong', path.split('/').pop()), element('small', detail));
  node.append(mark, text);
  return node;
}

/** One visible tree row. [context] supplies open, toggle, ops, redraw, commit and report from the list. */
export function rowNode(row, context) {
  const item = element('div', null, 'file-row');
  item.setAttribute('style', `--depth:${row.depth}`);
  if (row.type === 'folder') {
    const label = element('button', null, 'file-folder'); label.type = 'button';
    label.setAttribute('aria-expanded', String(row.open));
    label.onclick = () => context.toggle(row.path);
    const mark = element('span', row.open ? '▾' : '▸', 'file-folder-mark'); mark.setAttribute('aria-hidden', 'true');
    const text = element('span', null, 'file-card-text');
    text.append(element('strong', row.name), element('small', `${row.count} ${row.count === 1 ? 'file' : 'files'}, ${size(row.bytes)}`));
    label.append(mark, text);
    item.append(label, rowMenu(row, context, item));
    return item;
  }
  const file = row.file;
  const detail = [...(row.path === 'AGENTS.md' ? ['Project memory'] : []), file.createdBy === 'model' ? 'Created by AI' : kind(row.path), size(file.bytes || 0)].join(', ');
  const link = card(row.path, detail, () => context.open(row.path));
  if (file.createdBy === 'model') { link.dataset.createdBy = 'model'; const badge = element('span', 'AI', 'file-ai'); badge.setAttribute('aria-label', 'Created by AI'); link.append(badge); }
  item.append(link, rowMenu(row, context, item));
  return item;
}

function rowMenu(row, context, host) {
  const { ops } = context;
  if (!ops.move && !ops.remove) return element('span', null, 'file-row-menu-none');
  const menu = element('details', null, 'file-row-menu'), summary = element('summary', '⋯');
  summary.setAttribute('aria-label', `Actions for ${row.path}`);
  const options = element('div');
  if (ops.move) options.append(button('Rename or move', () => { menu.open = false; renameRow(row, context, host); }));
  if (ops.remove) options.append(button('Delete', () => removeRow(row, context), 'danger'));
  menu.append(summary, options);
  return menu;
}

/** Inline form replacing the row: a new path moves a file, or every file under a folder. */
function renameRow(row, context, host) {
  const input = element('input');
  input.value = row.path; input.maxLength = 160; input.autocomplete = 'off';
  input.setAttribute('autocapitalize', 'off'); input.setAttribute('aria-label', `New path for ${row.path}`);
  const form = element('form'), save = button(row.type === 'folder' ? 'Move folder' : 'Rename or move', null, 'primary'), cancel = button('Cancel', () => context.redraw());
  save.type = 'submit';
  form.onsubmit = event => {
    event.preventDefault();
    const to = input.value.trim().replace(/\/+$/, '');
    if (!to || to === row.path) { context.redraw(); return; }
    const action = row.type === 'folder'
      ? () => context.ops.moveFolder(row.path, to).then(result => finish(result, `Moved to ${to}`))
      : () => context.ops.move(row.path, to).then(result => finish({ moved: [{ from: row.path, ...result }] }, `Moved to ${to}`));
    attempt(action, context);
  };
  form.append(input, save, cancel);
  host.className = 'file-row file-rename';
  host.replaceChildren(form);
  input.focus();
}

async function removeRow(row, context) {
  const folder = row.type === 'folder';
  if (!await confirmAction({ title: folder ? 'Delete this folder?' : 'Delete this file?', text: folder ? `Delete folder ${row.path} and its ${row.count} ${row.count === 1 ? 'file' : 'files'}?` : `Delete ${row.path}?` })) return;
  const action = folder
    ? () => context.ops.removeFolder(row.path).then(result => finish({ removed: result.removed, failed: result.failed }, `Deleted ${row.path}`))
    : () => context.ops.remove(row.path).then(path => finish({ removed: [path] }, `Deleted ${row.path}`));
  attempt(action, context);
}

// A finished step, or the first failure of a folder step, updates the list with what really changed.
const finish = (result, done) => ({ ...result, done });

async function attempt(action, context) {
  try {
    const result = await action();
    context.commit(result);
    context.report(result.failed ? `Stopped at ${result.failed.path}: ${result.failed.message}` : result.done);
  } catch (error) {
    context.report(error.message);
    context.redraw();
  }
}

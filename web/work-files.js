import { treeRows } from './file-tree.js';
import { rowNode, card } from './file-rows.js';
export { card };
// The project's files as a folder tree; opening one shows it in the file viewer. Titles and paths are literal text.
const element = (tag, text, className) => { const node = document.createElement(tag); if (text != null) node.textContent = text; if (className) node.className = className; return node; };
export const memoryTemplate = '# Project memory\n\n## Preferences\n\n## Conventions\n\n## Decisions\n\n## Commands\n';

/** Lists the files as a tree. [actions] carries open, create and optionally move, moveFolder, remove and removeFolder. */
export function render(panel, files, actions = {}) {
  const section = element('section', null, 'work-files'), heading = element('div', null, 'work-files-heading');
  const form = element('form', null, 'work-new-file');
  form.id = 'work-new-file';
  const label = element('label', 'New file path', 'sr-only'), input = element('input');
  input.id = 'work-path'; label.htmlFor = input.id;
  input.placeholder = 'src/main.py'; input.maxLength = 160; input.required = true; input.autocomplete = 'off'; input.setAttribute('autocapitalize', 'off');
  const submit = element('button', 'New file', 'secondary'); submit.type = 'submit';
  const folder = element('button', 'New folder', 'secondary'); folder.type = 'button';
  // Folders have no record of their own: one appears once it holds a file, so this only prepares the path.
  folder.onclick = () => { input.value = 'folder/'; input.focus(); input.setSelectionRange?.(0, 6); };
  form.append(label, input, submit, folder);
  form.onsubmit = event => {
    event.preventDefault();
    const path = input.value.trim();
    if (!path) return;
    const existing = items.find(file => file.path === path);
    existing ? actions.open(existing.path) : actions.create(path);
  };
  heading.append(element('h3', 'Files'), form);
  section.append(heading);
  let items = [...files];
  if (!items.some(file => file.path === 'AGENTS.md')) {
    const memory = element('button', 'Create project memory', 'secondary'); memory.type = 'button';
    memory.onclick = () => actions.create('AGENTS.md', memoryTemplate);
    section.append(memory, element('p', 'Keep project preferences and decisions in AGENTS.md. Review the draft before creating the file.', 'small muted'));
  }
  const collapsed = new Set(), list = element('div', null, 'work-file-list'), report = element('p', null, 'small file-viewer-status');
  report.setAttribute('role', 'status');
  const ops = { move: actions.move, moveFolder: actions.moveFolder, remove: actions.remove, removeFolder: actions.removeFolder };
  // Changes made here update the visible list only; the project itself is reloaded by the next navigation.
  function commit({ moved = [], removed = [] }) {
    const movedFrom = new Map(moved.map(item => [item.from, item])), gone = new Set(removed);
    items = items.filter(file => !gone.has(file.path)).map(file => {
      const change = movedFrom.get(file.path);
      return change ? { ...file, path: change.path, version: change.version ?? file.version } : file;
    });
    redraw();
  }
  function redraw() {
    list.replaceChildren(...treeRows(items, collapsed).map(row => rowNode(row, context)));
    if (!items.length) list.append(element('p', 'No files yet. Ask in a conversation to create one, or add a file above.', 'muted work-empty'));
  }
  const context = {
    open: actions.open, ops, redraw, commit,
    report: message => { report.textContent = message; },
    toggle: path => { if (collapsed.has(path)) collapsed.delete(path); else collapsed.add(path); redraw(); },
  };
  redraw();
  section.append(list, report);
  panel.append(section);
}

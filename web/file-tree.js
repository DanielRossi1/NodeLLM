// Folder tree derived from flat project paths. Folders exist only while they contain files, as the server stores them.
const byKind = (a, b) => (a.type === b.type ? 0 : a.type === 'folder' ? -1 : 1) || a.name.localeCompare(b.name, 'en');

/** Nested nodes: folders keep their file count and byte total; files keep the project record. */
export function buildTree(files) {
  const root = { type: 'folder', name: '', path: '', children: new Map() };
  for (const file of files) {
    const parts = file.path.split('/');
    let node = root;
    parts.slice(0, -1).forEach((name, depth) => {
      const path = parts.slice(0, depth + 1).join('/');
      if (!node.children.has(name)) node.children.set(name, { type: 'folder', name, path, children: new Map(), count: 0, bytes: 0 });
      node = node.children.get(name);
      node.count += 1; node.bytes += file.bytes || 0;
    });
    node.children.set(parts.at(-1), { type: 'file', name: parts.at(-1), path: file.path, file });
  }
  return root;
}

/** Visible rows in display order, folders first; children of collapsed folders are left out. */
export function treeRows(files, collapsed = new Set()) {
  const rows = [];
  const walk = (node, depth) => {
    for (const child of [...node.children.values()].sort(byKind)) {
      if (child.type === 'file') { rows.push({ depth, type: 'file', name: child.name, path: child.path, file: child.file }); continue; }
      const open = !collapsed.has(child.path);
      rows.push({ depth, type: 'folder', name: child.name, path: child.path, count: child.count, bytes: child.bytes, open });
      if (open) walk(child, depth + 1);
    }
  };
  walk(buildTree(files), 0);
  return rows;
}

// Folder tree, rename/move/delete through project file requests (with rollback) and version history client calls.
import assert from 'node:assert/strict';
const { buildTree, treeRows } = await import('../web/file-tree.js');
const { moveFile, moveFolder, removeFile, removeFolder } = await import('../web/file-actions.js');
const history = await import('../web/file-history.js');
const project = 'p1', base = `/api/projects/${project}/files`;

const files = [
  { path: 'README.md', bytes: 10 }, { path: 'src/app/main.py', bytes: 20 },
  { path: 'src/util.js', bytes: 5 }, { path: 'src/app/x.py', bytes: 7 }, { path: 'AGENTS.md', bytes: 3 },
];
// Folders first, then files; each level sorted; counts and byte totals cover everything underneath.
const rows = treeRows(files).map(row => `${row.depth}:${row.type}:${row.path}`);
assert.deepEqual(rows, ['0:folder:src', '1:folder:src/app', '2:file:src/app/main.py', '2:file:src/app/x.py', '1:file:src/util.js', '0:file:AGENTS.md', '0:file:README.md']);
const src = treeRows(files).find(row => row.path === 'src');
assert.equal(src.count, 3); assert.equal(src.bytes, 32); assert.equal(src.open, true);
assert.equal(buildTree(files).children.get('src').children.get('app').count, 2, 'nested folders count their own files');
// Collapsed folders hide their children only; their siblings stay visible.
assert.deepEqual(treeRows(files, new Set(['src'])).map(row => row.path), ['src', 'AGENTS.md', 'README.md']);
assert.equal(treeRows(files, new Set(['src/app'])).find(row => row.path === 'src/app').open, false);
assert.ok(!treeRows(files, new Set(['src/app'])).some(row => row.path === 'src/app/main.py'));
assert.deepEqual(treeRows([]), [], 'no files, no rows');

// Mock project store: read returns content and version, write bumps the version and refuses a non-matching version.
function store(initial, { failDelete = [] } = {}) {
  const records = new Map(Object.entries(initial).map(([path, content]) => [path, { content, version: 1 }]));
  const calls = [];
  const client = async (url, options = {}) => {
    const body = options.body ? JSON.parse(options.body) : {};
    calls.push(`${options.method || 'GET'} ${url.replace(base, '')}`);
    const record = records.get(body.path);
    if (url === `${base}/read`) { if (!record) throw Object.assign(Error('File unavailable'), { status: 404 }); return { path: body.path, ...record }; }
    if (url === `${base}/write`) {
      const current = record?.version ?? 0;
      if (current !== body.expectedVersion) throw Object.assign(Error('changed'), { status: 409 });
      records.set(body.path, { content: body.content, version: current + 1 });
      return { path: body.path, version: current + 1 };
    }
    if (url === `${base}/delete`) {
      if (failDelete.includes(body.path)) throw Object.assign(Error('storage busy'), { status: 503 });
      if (!record || record.version !== body.expectedVersion) throw Object.assign(Error('changed'), { status: 409 });
      records.delete(body.path); return { deleted: true };
    }
    throw Error(`unexpected ${url}`);
  };
  return { client, records, calls };
}

// Rename is a copy then a delete; both steps check versions.
let s = store({ 'a.py': 'print(1)' });
assert.deepEqual(await moveFile(s.client, project, 'a.py', 'lib/b.py'), { path: 'lib/b.py', version: 1 });
assert.deepEqual([...s.records.keys()], ['lib/b.py']);
assert.equal(s.records.get('lib/b.py').content, 'print(1)', 'content moves unchanged');
assert.deepEqual(await moveFile(s.client, project, 'lib/b.py', 'lib/b.py'), { path: 'lib/b.py', version: null }, 'same path is a no-op');

// A target that already exists is refused and the source stays intact.
s = store({ 'a.py': 'a', 'b.py': 'b' });
await assert.rejects(moveFile(s.client, project, 'a.py', 'b.py'), error => /already exists at b\.py/.test(error.message));
assert.deepEqual([...s.records.keys()].sort(), ['a.py', 'b.py']);

// When the old record cannot be removed, the copy is removed again: no silent duplicate.
s = store({ 'a.py': 'a' }, { failDelete: ['a.py'] });
await assert.rejects(moveFile(s.client, project, 'a.py', 'c.py'), error => /a\.py was not moved: storage busy/.test(error.message));
assert.deepEqual([...s.records.keys()], ['a.py'], 'the copy is rolled back');
// If the rollback fails as well, the message says where the copy remains.
s = store({ 'a.py': 'a' }, { failDelete: ['a.py', 'c.py'] });
await assert.rejects(moveFile(s.client, project, 'a.py', 'c.py'), error => /copy remains at c\.py/.test(error.message));

// Folder moves keep relative paths and stop at the first failure, reporting what already moved.
s = store({ 'src/a.py': 'a', 'src/sub/b.py': 'b', 'other.py': 'o' });
const list = [{ path: 'src/a.py' }, { path: 'src/sub/b.py' }, { path: 'other.py' }];
const done = await moveFolder(s.client, project, list, 'src', 'lib');
assert.deepEqual(done.moved.map(item => item.path), ['lib/a.py', 'lib/sub/b.py']);
assert.equal(done.failed, null);
assert.deepEqual([...s.records.keys()].sort(), ['lib/a.py', 'lib/sub/b.py', 'other.py']);
await assert.rejects(moveFolder(s.client, project, list, 'lib', 'lib/inner'), error => /into itself/.test(error.message));
s = store({ 'src/a.py': 'a', 'src/b.py': 'b' }, { failDelete: ['src/b.py'] });
const partial = await moveFolder(s.client, project, [{ path: 'src/a.py' }, { path: 'src/b.py' }], 'src', 'lib');
assert.deepEqual(partial.moved.map(item => item.path), ['lib/a.py'], 'the first file moved');
assert.equal(partial.failed.path, 'src/b.py');

// Deletes read the current version first; folder deletes stop at the first failure.
s = store({ 'x.py': 'x', 'sub/y.py': 'y' });
assert.equal(await removeFile(s.client, project, 'x.py'), 'x.py');
assert.deepEqual(s.calls.slice(-2), ['POST /read', 'POST /delete']);
const removed = await removeFolder(s.client, project, [{ path: 'sub/y.py' }], 'sub');
assert.deepEqual(removed, { removed: ['sub/y.py'], failed: null });
assert.equal(s.records.size, 0);

// Version history: unavailable on older nodes (404), lists, reads and restores through the files routes.
const seen = [];
const historyClient = async (url, options = {}) => {
  seen.push([url, options.method || 'GET', options.body ? JSON.parse(options.body) : null]);
  if (url.includes('/history')) { if (url.includes('missing')) throw Object.assign(Error('Project operation unavailable'), { status: 404 }); return { path: 'a b.py', versions: [{ version: 2, sha256: 'x', bytes: 3, at: '2026-11-20T10:00:00Z', author: 'user' }] }; }
  if (url.includes('/version')) return { content: 'old text' };
  if (url.endsWith('/restore')) return { version: 3 };
  throw Error(url);
};
assert.deepEqual(await history.listVersions(historyClient, project, 'a b.py'), [{ version: 2, sha256: 'x', bytes: 3, at: '2026-11-20T10:00:00Z', author: 'user' }]);
assert.equal(seen[0][0], `${base}/history?path=a%20b.py`, 'paths are encoded in the query');
assert.equal(await history.readVersion(historyClient, project, 'a b.py', 2), 'old text');
assert.equal(seen[1][0], `${base}/version?path=a%20b.py&version=2`);
await history.restoreVersion(historyClient, project, 'a b.py', 2);
assert.deepEqual(seen[2], [`${base}/restore`, 'POST', { path: 'a b.py', version: 2 }]);
await assert.rejects(history.listVersions(historyClient, project, 'missing.py'), error => history.historyUnavailable(error));
assert.equal(history.historyUnavailable(Object.assign(Error('x'), { status: 409 })), false);
assert.equal(history.whenOf(1700000000), history.whenOf(1700000000 * 1000), 'seconds and milliseconds agree');
assert.equal(history.whenOf('not a date'), 'not a date', 'unreadable times are shown as written');
console.log('File tree checks passed: folders from paths, collapse, rename/move with rollback, folder moves, deletes and version history calls');

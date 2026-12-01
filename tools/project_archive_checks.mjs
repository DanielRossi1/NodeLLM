// Host checks for web/project-archive.js: chunk concatenation, checksum, session cleanup and import limits.
import assert from 'node:assert/strict';
import { exportProject, importProject, CHUNK_BYTES, MAX_ARCHIVE_BYTES } from '../web/project-archive.js';

const archive = Uint8Array.from({ length: 70000 }, (_, index) => (index * 37 + 11) & 255);
const hex = buffer => [...new Uint8Array(buffer)].map(value => value.toString(16).padStart(2, '0')).join('');
const sha256 = async bytes => hex(await crypto.subtle.digest('SHA-256', bytes));
const digest = await sha256(archive);

/** Fake node for the export session: serves 30 KiB base64 chunks of [bytes], exactly as the server does. */
function exportNode(calls, { sha = digest, bytes = archive } = {}) {
  const session = { id: 'e1', fileName: 'Demo.zip', bytes: bytes.length, sha256: sha, chunkBytes: CHUNK_BYTES };
  return async (path, options = {}) => {
    const method = options.method || 'GET';
    calls.push(`${method} ${path}`);
    if (path === '/api/projects/p1/archive') return session;
    const chunk = path.match(/^\/api\/projects\/archives\/e1\/chunks\/(\d+)$/);
    if (chunk) {
      const offset = Number(chunk[1]), end = Math.min(bytes.length, offset + CHUNK_BYTES);
      return { base64: Buffer.from(bytes.subarray(offset, end)).toString('base64'), next: end, done: end === bytes.length };
    }
    if (path === '/api/projects/archives/e1' && method === 'DELETE') return { deleted: true };
    throw new Error(`unexpected ${method} ${path}`);
  };
}

// Export: multi-chunk archive is saved byte for byte, with the session closed afterwards.
{
  const calls = [];
  let saved = null;
  const result = await exportProject(exportNode(calls), { id: 'p1' }, {
    save: async (blob, name) => { saved = { bytes: new Uint8Array(await blob.arrayBuffer()), name, type: blob.type }; return 'saved'; },
  });
  assert.equal(result, 'saved');
  assert.deepEqual(saved.bytes, archive);
  assert.equal(saved.name, 'Demo.zip');
  assert.equal(saved.type, 'application/zip');
  assert.equal(calls.at(-1), 'DELETE /api/projects/archives/e1');
  assert.equal(calls.filter(call => call.includes('/chunks/')).length, 3, 'a 70000-byte archive takes three 30 KiB chunks');
}

// Export: progress and the saved file name are reported; a failed export reports nothing as saved.
{
  const messages = [];
  const result = await exportProject(exportNode([]), { id: 'p1' }, { notify: text => messages.push(text), save: async () => 'saved' });
  assert.equal(result, 'saved');
  assert.deepEqual(messages, ['Preparing the project archive…', 'Archive ready: Demo.zip.', 'Saved Demo.zip.']);
  const cancelled = [];
  assert.equal(await exportProject(exportNode([]), { id: 'p1' }, { notify: text => cancelled.push(text), save: async () => 'cancelled' }), 'cancelled');
  assert.equal(cancelled.at(-1), 'Export cancelled.');
  const failed = [];
  await assert.rejects(exportProject(exportNode([], { sha: '0'.repeat(64) }), { id: 'p1' }, { notify: text => failed.push(text), save: async () => 'saved' }), /checksum mismatch/);
  assert.ok(!failed.some(text => text.startsWith('Saved')), 'a failed export is never reported as saved');
}

// Export: a checksum mismatch is refused, nothing is saved, and the session is still closed.
{
  const calls = [];
  let saved = false;
  await assert.rejects(exportProject(exportNode(calls, { sha: '0'.repeat(64) }), { id: 'p1' }, {
    save: async () => { saved = true; return 'saved'; },
  }), /checksum mismatch/);
  assert.equal(saved, false);
  assert.equal(calls.at(-1), 'DELETE /api/projects/archives/e1');
}

// Import: chunks carry their offsets, the digest and size are declared first, and the commit creates the project.
{
  const calls = [];
  const posts = [];
  const node = async (path, options = {}) => {
    const method = options.method || 'GET';
    calls.push(`${method} ${path}`);
    const body = options.body ? JSON.parse(options.body) : null;
    if (path === '/api/projects/imports') { posts.push(body); return { id: 'i1', chunkBytes: CHUNK_BYTES }; }
    if (path === '/api/projects/imports/i1/chunks') { posts.push(body); return { next: body.offset + Buffer.from(body.base64, 'base64').length }; }
    if (path === '/api/projects/imports/i1/commit') return { id: 'np', title: 'Demo project' };
    if (path === '/api/projects/imports/i1' && method === 'DELETE') return { deleted: true };
    throw new Error(`unexpected ${method} ${path}`);
  };
  const file = { name: 'Demo project.zip', size: archive.length, arrayBuffer: async () => archive.slice().buffer };
  const project = await importProject(node, file);
  assert.equal(project.id, 'np');
  const [declared, ...chunks] = posts;
  assert.deepEqual(declared, { title: 'Demo project', bytes: archive.length, sha256: digest });
  assert.deepEqual(chunks.map(chunk => chunk.offset), [0, CHUNK_BYTES, 2 * CHUNK_BYTES]);
  const joined = Buffer.concat(chunks.map(chunk => Buffer.from(chunk.base64, 'base64')));
  assert.deepEqual(new Uint8Array(joined), archive);
  assert.equal(calls.at(-1), 'DELETE /api/projects/imports/i1', 'the upload session is closed after commit');
}

// Import: an oversized file is refused before any request, and a failing chunk still closes the session.
{
  const calls = [];
  const node = async path => { calls.push(path); return {}; };
  await assert.rejects(importProject(node, { name: 'big.zip', size: MAX_ARCHIVE_BYTES + 1, arrayBuffer: async () => new ArrayBuffer(0) }), /4 MiB/);
  assert.equal(calls.length, 0);
  const failing = async (path, options = {}) => {
    if (path === '/api/projects/imports') return { id: 'i2' };
    if (path === '/api/projects/imports/i2/chunks') return { next: 1 };
    if (path === '/api/projects/imports/i2' && options.method === 'DELETE') { calls.push('closed'); return {}; }
    throw new Error('unexpected');
  };
  await assert.rejects(importProject(failing, { name: 'x.zip', size: 4, arrayBuffer: async () => new Uint8Array([1, 2, 3, 4]).buffer }), /offset changed/);
  assert.deepEqual(calls, ['closed']);
}
console.log('Project archive web checks passed: export bytes and checksum, session cleanup, import chunks and limits');

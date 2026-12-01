// Rename, move and delete as project file requests. Rename is a write to the new path followed by a delete of the old
// record, both guarded by versions; if the delete fails the copy is removed again, so no silent duplicate remains.
const post = (client, projectId, operation, body) => client(`/api/projects/${projectId}/files/${operation}`, { method: 'POST', body: JSON.stringify(body) });
const conflict = (error, message) => (error?.status === 409 ? Error(message) : error);

/** Moves [from] to [to]; resolves with {path, version} of the new record. */
export async function moveFile(client, projectId, from, to) {
  if (from === to) return { path: to, version: null };
  const source = await post(client, projectId, 'read', { path: from });
  const copy = await post(client, projectId, 'write', { path: to, content: source.content, expectedVersion: 0 })
    .catch(error => { throw conflict(error, `A file already exists at ${to}, or the list is out of date. Reload the project and try again.`); });
  try {
    await post(client, projectId, 'delete', { path: from, expectedVersion: source.version });
  } catch (error) {
    const rolledBack = await post(client, projectId, 'delete', { path: to, expectedVersion: copy.version }).then(() => true, () => false);
    throw Error(rolledBack ? `${from} was not moved: ${error.message}` : `${from} was not moved and a copy remains at ${to}: ${error.message}`);
  }
  return { path: to, version: copy.version };
}

/** Moves every file under [from] to the same relative place under [to]; stops at the first failure and reports it. */
export async function moveFolder(client, projectId, files, from, to) {
  if (from === to) return { moved: [], failed: null };
  if (to.startsWith(`${from}/`)) throw Error('A folder cannot be moved into itself.');
  const moved = [];
  for (const file of files.filter(item => item.path.startsWith(`${from}/`))) {
    const target = to + file.path.slice(from.length);
    try { moved.push({ from: file.path, ...(await moveFile(client, projectId, file.path, target)) }); }
    catch (error) { return { moved, failed: { path: file.path, message: error.message } }; }
  }
  return { moved, failed: null };
}

/** Deletes [path] after reading its current version, so a newer edit is never removed silently. */
export async function removeFile(client, projectId, path) {
  const source = await post(client, projectId, 'read', { path });
  await post(client, projectId, 'delete', { path, expectedVersion: source.version });
  return path;
}

/** Deletes every file under [folder]; stops at the first failure and reports the paths already removed. */
export async function removeFolder(client, projectId, files, folder) {
  const removed = [];
  for (const file of files.filter(item => item.path.startsWith(`${folder}/`))) {
    try { removed.push(await removeFile(client, projectId, file.path)); }
    catch (error) { return { removed, failed: { path: file.path, message: error.message } }; }
  }
  return { removed, failed: null };
}

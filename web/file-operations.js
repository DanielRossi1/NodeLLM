// Project-bound file operations for the list: each call uses the project's id and current file records.
import { moveFile, moveFolder, removeFile, removeFolder } from './file-actions.js';
export function projectFileOperations(project, client) {
  const files = () => project.files || [];
  return {
    move: (from, to) => moveFile(client, project.id, from, to),
    moveFolder: (from, to) => moveFolder(client, project.id, files(), from, to),
    remove: path => removeFile(client, project.id, path),
    removeFolder: folder => removeFolder(client, project.id, files(), folder),
  };
}

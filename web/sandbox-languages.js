// Languages the node runs in its sandbox, read once per session so the editor gates Run from the server list, not from web code.
import { extension } from './file-kind.js';
import { onUserReset } from './api.js';
// Used only when the node cannot be asked; these two were the first languages and are always compiled in.
export const FALLBACK_LANGUAGES = Object.freeze([
  Object.freeze({ id: 'javascript', label: 'JavaScript', runtime: '', extensions: Object.freeze(['js']) }),
  Object.freeze({ id: 'python', label: 'Python', runtime: '', extensions: Object.freeze(['py']) }),
]);
let cached = null, pending = null;

// Every entry must have an id, label and extension list; one unreadable entry makes the whole answer a failure (fallback, not cached).
function normalize(data) {
  if (!Array.isArray(data?.languages)) throw new Error('The node sent no language list.');
  return data.languages.map(item => {
    if (typeof item?.id !== 'string' || typeof item.label !== 'string' || !Array.isArray(item.extensions)
      || !item.extensions.every(value => typeof value === 'string')) throw new Error('The node sent an unreadable language.');
    return { id: item.id, label: item.label, runtime: typeof item.runtime === 'string' ? item.runtime : '',
      extensions: item.extensions.map(value => value.toLowerCase()) };
  });
}

/** Resolves the node's runnable languages. A successful answer is cached for the session; a failure gives the fallback and is retried later.
 * Concurrent callers with the same client share one request; a different client never waits on another client's request. */
export function sandboxLanguages(client) {
  if (cached) return Promise.resolve(cached);
  if (pending?.client === client) return pending.promise;
  const promise = client('/api/sandbox/languages')
    .then(data => { cached = normalize(data); return cached; })
    .catch(() => FALLBACK_LANGUAGES);
  pending = { client, promise };
  promise.finally(() => { if (pending?.promise === promise) pending = null; });
  return promise;
}

/** The language that runs [path], by its extension, or null when Run does not apply. */
export function runLanguageFor(path, languages) {
  const ext = extension(path);
  return ext ? languages.find(language => language.extensions.includes(ext)) || null : null;
}

// Signing out or changing the key asks the node again: the list is not kept across users.
onUserReset(() => { cached = null; pending = null; });

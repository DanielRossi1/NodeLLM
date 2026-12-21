// The id of one speech session (a dictation conversation on this page, or one browser hands-free run). The node pins the language
// it detects on the first long utterance of a session when the language is Automatic and the phone locale gives none, and detects
// again only under a new id (docs/speech.md, "Language"). The id carries no identity: the node keys it by the signed-in user.
const fresh = () => (globalThis.crypto?.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`).replace(/[^A-Za-z0-9_.-]/g, '').slice(0, 64);
let current = fresh();

export const speechSession = {
  /** The id in effect: the same for every dictation of this page until [renew]. */
  id: () => current,
  /** Starts a new session (a saved language setting, a new hands-free run): the node detects the language again. */
  renew: () => (current = fresh()),
};

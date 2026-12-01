// One-time key handed over by the phone's QR code as a URL fragment (#key=...). Fragments never reach the server. The
// fragment is removed from the CURRENT history entry (never by adding one) before any other module runs. If that is
// impossible the key is not used (fail closed) and the page tells the user. The key only pre-fills the sign-in form.
const KEY = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.[A-Za-z0-9_-]{43}$/;   // KeyRegistry.issue format

/** Replaces the current entry: replaceState, else location.replace('#') (same-document, no new entry, no reload). */
function clear(location, history) {
  try { history.replaceState(null, '', location.pathname + location.search); return true; } catch { /* next */ }
  try { location.replace('#'); return true; } catch { return false; }
}

/** {key, cleared}: key is the handed-over key only when it was removed from history and has the exact format. */
export function takeHandoffKey(location = window.location, history = window.history) {
  const hash = location.hash || '';
  if (!hash.startsWith('#key=')) return { key: null, cleared: true };
  const cleared = clear(location, history), key = hash.slice('#key='.length);
  return { key: cleared && KEY.test(key) ? key : null, cleared };
}

/** Read once while this module is evaluated: app.js imports it first, so no other module runs with the fragment present. */
export const handoff = typeof window === 'undefined' ? { key: null, cleared: true } : takeHandoffKey();

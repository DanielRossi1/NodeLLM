// Voice choice per platform kind: "app" (the phone's TextToSpeech) and "browser" (window.speechSynthesis). The choice is stored in
// the signed-in user's profile as speechVoiceApp / speechVoiceBrowser; '' is "Automatic (match the answer's language)".
// A saved voice that the device no longer lists falls back to automatic, and the page says so once (takeFallbackNotice).
import * as api from './api.js';

export const AUTOMATIC = '';
export const PROFILE_KEYS = Object.freeze({ app: 'speechVoiceApp', browser: 'speechVoiceBrowser' });
export const MAXIMUM_VOICES = 200;
const MAXIMUM_ID = 200;
const LANGUAGE = /^[a-z]{2,3}(-[A-Za-z0-9]{1,8})*$/;
const CONTROL = /[\u0000-\u001f\u007f]/;
export const FALLBACK_NOTICE = 'The voice you chose is no longer installed on this device. Using the automatic voice for the answer language.';

/** A voice id or name the page accepts: 1 to 200 characters, no control characters. */
export function validId(value) { return typeof value === 'string' && value.length >= 1 && value.length <= MAXIMUM_ID && !CONTROL.test(value); }

/** A stored preference: automatic, or one valid voice id. */
export function validPreference(value) { return value === AUTOMATIC || validId(value); }

/**
 * Validates a device voice list: keeps {id, name, lang, quality} in device order, drops malformed and duplicate entries and
 * every voice that needs the network, and caps the result at MAXIMUM_VOICES. Anything that is not a list gives an empty list.
 */
export function parseVoices(list) {
  if (!Array.isArray(list)) return [];
  const seen = new Set(), out = [];
  for (const item of list) {
    if (out.length >= MAXIMUM_VOICES) break;
    if (!item || typeof item !== 'object' || item.requiresNetwork === true) continue;
    const id = item.id;
    if (!validId(id) || seen.has(id)) continue;
    const lang = typeof item.lang === 'string' ? item.lang : '';
    if (!LANGUAGE.test(lang)) continue;
    const name = validId(item.name) ? item.name : id;
    const quality = Number.isFinite(item.quality) ? Math.min(1000, Math.max(0, Math.trunc(item.quality))) : 0;
    seen.add(id);
    out.push({ id, name, lang, quality });
  }
  return out;
}

/** The voice a preference resolves to on this device: the saved voice when it is listed, else automatic with fellBack set. */
export function chooseVoice(voices, preference) {
  if (!preference) return { voice: null, fellBack: false };
  const voice = (voices ?? []).find(candidate => candidate.id === preference) ?? null;
  return { voice, fellBack: voice === null };
}

/** The profile store: one request to read, one PATCH per save. */
export function profileVoiceStore() {
  return {
    async load() {
      if (!api.connected()) return { app: AUTOMATIC, browser: AUTOMATIC };
      const profile = await api.sessionClient()('/api/profile');
      return Object.fromEntries(Object.entries(PROFILE_KEYS).map(([kind, key]) => [kind, validPreference(profile[key]) ? profile[key] : AUTOMATIC]));
    },
    async save(kind, id) {
      if (!api.connected()) throw new Error('Sign in to save this voice.');
      await api.sessionClient()('/api/profile', { method: 'PATCH', body: JSON.stringify({ [PROFILE_KEYS[kind]]: id }) });
    },
  };
}

/**
 * The saved preferences of the signed-in user, one per kind. [onChange] runs after a load or a save with (kind, id), so the app
 * adapter can hand the choice to the phone. The fallback notice is returned once per kind until the user saves a new choice.
 */
export function createVoicePreferences({ store = profileVoiceStore(), onChange = () => {} } = {}) {
  const saved = { app: AUTOMATIC, browser: AUTOMATIC }, noticed = { app: false, browser: false };
  const apply = (kind, id) => { saved[kind] = id; onChange(kind, id); };
  return {
    preferred: kind => saved[kind] ?? AUTOMATIC,
    async load() {
      try {
        const loaded = await store.load();
        for (const kind of Object.keys(PROFILE_KEYS)) apply(kind, validPreference(loaded?.[kind]) ? loaded[kind] : AUTOMATIC);
      } catch { for (const kind of Object.keys(PROFILE_KEYS)) apply(kind, AUTOMATIC); }
      return { ...saved };
    },
    async save(kind, id) {
      if (!PROFILE_KEYS[kind]) throw new Error('Unknown voice kind.');
      if (!validPreference(id)) throw new Error('Choose a voice from the list.');
      await store.save(kind, id);
      noticed[kind] = false;
      apply(kind, id);
      return id;
    },
    /** The notice for a fallback, once per kind; '' otherwise. */
    takeFallbackNotice(kind, fellBack) {
      if (!fellBack || noticed[kind]) return '';
      noticed[kind] = true;
      return FALLBACK_NOTICE;
    },
    reset() { for (const kind of Object.keys(PROFILE_KEYS)) { noticed[kind] = false; apply(kind, AUTOMATIC); } },
  };
}

const changeListeners = new Set();
/** Runs after every load or save of a preference with (kind, id); returns the unsubscribe. */
export function onVoicePreferenceChange(listener) { changeListeners.add(listener); return () => changeListeners.delete(listener); }
/** The signed-in user's choice; the app's voice is pushed to the phone at each change, the browser's is read on every speak. */
export const voicePreferences = createVoicePreferences({ onChange: (kind, id) => { for (const listener of changeListeners) listener(kind, id); } });
api.onUserReset(() => voicePreferences.reset());

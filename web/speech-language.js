// The speech language preference (Profile > Personalization), stored per user as `speechLanguage`. It is sent with
// hands-free turns and with the hands-free start to the phone. '' is Automatic: nothing is sent and the engine detects
// the language. The codes are whisper's own and match SpeechLanguage.codes on the node.
import * as api from './api.js';
import { speechSession } from './speech-session.js';

export const SPEECH_LANGUAGES = Object.freeze([
  ['', 'Automatic'], ['it', 'Italiano'], ['en', 'English'], ['fr', 'Français'], ['de', 'Deutsch'], ['es', 'Español'], ['pt', 'Português'],
]);
const CODES = new Set(SPEECH_LANGUAGES.map(([code]) => code));
let value = '';

export const speechLanguage = {
  /** The preference in effect now ('' for Automatic). Changes only through load, save or sign-out. */
  current: () => value,
  /** Reads the signed-in user's saved preference. Signed out, or an unknown stored value, means Automatic. */
  async load() {
    if (!api.connected()) { value = ''; return value; }
    const profile = await api.sessionClient()('/api/profile');
    value = CODES.has(profile.speechLanguage) ? profile.speechLanguage : '';
    return value;
  },
  async save(code) {
    if (!CODES.has(code)) throw new Error('Unknown speech language.');
    await api.sessionClient()('/api/profile', { method: 'PATCH', body: JSON.stringify({ speechLanguage: code }) });
    value = code;
    speechSession.renew(); // a changed setting is a new session: the node detects again
  },
  reset() { value = ''; },
};

api.onUserReset(() => speechLanguage.reset());

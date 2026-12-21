// The voice message preference (Profile > Personalization), stored per user as `sendVoiceMessages`. Off (the default) puts a
// finished dictation into the message box so the person can edit it first. On sends the transcript at once through the
// normal send path. Only the page's dictation reads it; a cancelled or empty recording never reaches the send.
import * as api from './api.js';

let value = false;

export const voiceSend = {
  /** The preference in effect now. Changes only through load, save or sign-out. */
  current: () => value,
  /** Reads the signed-in user's saved preference. Signed out means off and no request. */
  async load() {
    if (!api.connected()) { value = false; return value; }
    const profile = await api.sessionClient()('/api/profile');
    value = profile.sendVoiceMessages === true;
    return value;
  },
  async save(on) {
    if (typeof on !== 'boolean') throw new Error('Voice message preference must be on or off.');
    await api.sessionClient()('/api/profile', { method: 'PATCH', body: JSON.stringify({ sendVoiceMessages: on }) });
    value = on;
  },
  reset() { value = false; },
};

api.onUserReset(() => voiceSend.reset());

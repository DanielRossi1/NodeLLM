import * as api from './api.js';
import { THEMES, setTheme, themePreference } from './theme.js';
import { rememberFilter } from './history-kind.js';

/** Legacy browser values and unknown ids resolve to System; the node stores only known theme ids. */
export const normalizeTheme = value => (THEMES.some(theme => theme.id === value) ? value : 'system');

/** Saves the choice on this user's profile, so it follows the account to other devices. localStorage stays the local cache. */
export function saveThemeChoice(choice) {
  if (!api.connected()) return Promise.resolve();
  return api.sessionClient()('/api/profile', { method: 'PATCH', body: JSON.stringify({ theme: choice }) });
}

/** Persists quick-toggle choices (dispatched by theme.js) to the profile; the picker saves its own choices directly. */
export function bindThemeChoiceSaving(target = globalThis) {
  target.addEventListener?.('nodellm:theme-choice', event => { saveThemeChoice(event.detail).catch(() => {}); });
}

/** Applies the account theme after sign-in. An account with no saved theme adopts this browser's choice once. Best effort: sign-in never waits on it. */
export async function syncThemeWithAccount() {
  if (!api.connected()) return;
  try {
    const profile = await api.sessionClient()('/api/profile');
    rememberFilter(profile.historyKind); // the same profile read also restores the chat drawer's saved kind filter
    if (profile.theme) {
      const remote = normalizeTheme(profile.theme);
      if (remote !== themePreference()) setTheme(remote);
    } else if (themePreference() !== 'system') await saveThemeChoice(themePreference());
  } catch {
    // The local choice keeps working; the next change or sign-in retries.
  }
}

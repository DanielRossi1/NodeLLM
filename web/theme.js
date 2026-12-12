import * as native from './native.js';

/** Stored values are theme ids. 'light', 'dark' and 'system' keep their pre-existing meaning. */
export const THEMES = [
  { id: 'system', label: 'System', dark: null },
  { id: 'light', label: 'Light', dark: false },
  { id: 'dark', label: 'Dark', dark: true },
  { id: 'midnight', label: 'Midnight', dark: true },
  { id: 'forest', label: 'Forest', dark: true },
  { id: 'sand', label: 'Sand', dark: false },
  { id: 'ocean', label: 'Ocean', dark: false },
  { id: 'contrast', label: 'High contrast', dark: false },
];
const STORAGE_KEY = 'nodellm-theme';
const DARK_QUERY = '(prefers-color-scheme: dark)';
const known = id => THEMES.some(theme => theme.id === id);

export function themePreference() {
  return document.documentElement.dataset.theme || 'system';
}
/** True when the theme resolves to a dark surface; 'system' follows the operating system. */
export function isDarkTheme(id = themePreference()) {
  const theme = THEMES.find(item => item.id === id);
  return theme?.dark ?? matchMedia(DARK_QUERY).matches;
}
export function setTheme(theme) {
  if (!known(theme)) return;
  if (theme === 'system') delete document.documentElement.dataset.theme;
  else document.documentElement.dataset.theme = theme;
  try {
    if (theme === 'system') localStorage.removeItem(STORAGE_KEY);
    else localStorage.setItem(STORAGE_KEY, theme);
  } catch {}
}
export function initializeTheme() {
  const root = document.documentElement;
  const system = matchMedia(DARK_QUERY);
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    if (known(stored) && stored !== 'system') root.dataset.theme = stored;
  } catch {}
  const toggle = document.querySelector('#theme');
  const sync = () => {
    native.setAppearance(getComputedStyle(root).getPropertyValue('--panel').trim());
    const dark = isDarkTheme();
    if (toggle) {
      const label = dark ? 'Use light theme' : 'Use dark theme';
      toggle.setAttribute('aria-label', label);
      toggle.title = label;
      toggle.setAttribute('aria-pressed', String(dark));
    }
  };
  if (toggle) toggle.onclick = () => {
    const choice = isDarkTheme() ? 'light' : 'dark';
    setTheme(choice);
    // The quick toggle must survive account sync on reload, like the picker choice does.
    if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function')
      window.dispatchEvent(new CustomEvent('nodellm:theme-choice', { detail: choice }));
  };
  new MutationObserver(sync).observe(root, { attributes: true, attributeFilter: ['data-theme'] });
  system.addEventListener('change', sync);
  sync();
}

import { THEMES, setTheme, themePreference } from './theme.js';
import { saveThemeChoice } from './theme-sync.js';

// Each swatch carries its own data-theme, so the card shows that theme's real tokens, not a copy of its colors.
const face = id => `<span class="theme-face" data-theme="${id}"><span class="theme-face-panel"><b>Aa</b><span class="theme-chips"><i></i><i></i><i></i><i></i></span></span></span>`;
const swatch = id => id === 'system'
  ? `<span class="theme-split"><span class="theme-half" data-theme="light"><span class="theme-face-panel"></span></span><span class="theme-half" data-theme="dark"><span class="theme-face-panel"></span></span></span>`
  : face(id);

export function markup() {
  return `<div class="theme-grid" role="group" aria-label="Theme">${THEMES.map(({ id, label }) =>
    `<button type="button" class="theme-card" data-theme-choice="${id}" aria-pressed="false"><span class="theme-preview">${swatch(id)}</span><span class="theme-name">${label}</span><span class="theme-state">Current</span></button>`).join('')}</div><p id="theme-status" class="sr-only" role="status" aria-live="polite"></p>`;
}

/** Wires the picker cards; returns the function that repaints the pressed state. */
export function bindThemePicker(scope = document) {
  const buttons = [...scope.querySelectorAll('[data-theme-choice]')];
  const paint = () => buttons.forEach(button => button.setAttribute('aria-pressed', String(button.dataset.themeChoice === themePreference())));
  buttons.forEach(button => button.onclick = () => {
    const choice = button.dataset.themeChoice;
    setTheme(choice);
    paint();
    const status = scope.querySelector('#theme-status');
    const label = THEMES.find(theme => theme.id === choice)?.label ?? choice;
    if (status) status.textContent = `Theme set to ${label}.`;
    saveThemeChoice(choice).catch(error => { if (status) status.textContent = `Theme set to ${label} on this device. Your account was not updated: ${error.message}`; });
  });
  paint();
  return paint;
}

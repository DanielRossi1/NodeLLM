// Theme picker and persistence: every theme is offered, applies instantly, persists, and legacy values still map.
import assert from 'node:assert/strict';
import { THEMES, initializeTheme, isDarkTheme, setTheme, themePreference } from '../web/theme.js';
import { bindThemePicker, markup } from '../web/theme-picker.js';

const storage = new Map();
const root = { dataset: {}, setAttribute() {} };
let systemDark = false;
let observed = null;
const toggle = { attributes: {}, setAttribute(key, value) { this.attributes[key] = value; } };
const status = { textContent: '' };
globalThis.localStorage = { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) };
globalThis.matchMedia = () => ({ get matches() { return systemDark; }, addEventListener() {} });
globalThis.getComputedStyle = () => ({ getPropertyValue: () => '#ffffff' });
globalThis.MutationObserver = class { constructor(callback) { observed = callback; } observe() {} };
globalThis.document = { documentElement: root, querySelector: selector => (selector === '#theme' ? toggle : status) };

// Markup offers each stored id once, as a toggle button that keeps its name for assistive technology.
const html = markup();
for (const theme of THEMES) assert.ok(html.includes(`data-theme-choice="${theme.id}"`) && html.includes(theme.label), `picker lacks ${theme.id}`);
assert.equal((html.match(/data-theme-choice=/g) ?? []).length, THEMES.length);

// Buttons record their choice; clicking applies it instantly, persists it and announces it.
const buttons = THEMES.map(theme => ({ dataset: { themeChoice: theme.id }, attributes: {}, setAttribute(k, v) { this.attributes[k] = v; }, onclick: null }));
globalThis.document.querySelectorAll = () => buttons;
const paint = bindThemePicker();
buttons.find(button => button.dataset.themeChoice === 'midnight').onclick();
assert.equal(themePreference(), 'midnight');
assert.equal(storage.get('nodellm-theme'), 'midnight');
assert.equal(buttons.filter(button => button.attributes['aria-pressed'] === 'true').length, 1);
assert.equal(status.textContent, 'Theme set to Midnight.');
buttons.find(button => button.dataset.themeChoice === 'system').onclick();
assert.equal(themePreference(), 'system');
assert.equal(storage.has('nodellm-theme'), false, 'System removes the stored choice');
paint();

// Legacy stored values keep their meaning; unknown values fall back to System.
for (const [stored, expected] of [['light', 'light'], ['dark', 'dark'], ['midnight', 'midnight'], ['contrast', 'contrast'], ['system', 'system'], ['purple', 'system']]) {
  storage.clear(); storage.set('nodellm-theme', stored); delete root.dataset.theme;
  initializeTheme();
  assert.equal(themePreference(), expected, `stored ${stored}`);
}

// The header toggle flips to the opposite surface, whatever named theme is active.
const toggleFrom = (id) => { setTheme(id); toggle.onclick(); return themePreference(); };
assert.equal(toggleFrom('midnight'), 'light');
assert.equal(toggleFrom('sand'), 'dark');
assert.equal(toggleFrom('light'), 'dark');
assert.equal(toggleFrom('forest'), 'light');
// System resolves through the OS preference, and only Light and Dark are considered by the toggle.
setTheme('system'); systemDark = true; assert.equal(isDarkTheme(), true);
systemDark = false; assert.equal(isDarkTheme(), false);
assert.equal(observed === null, false, 'attribute observer is registered');

// Storage failures never block the instant change.
globalThis.localStorage.setItem = () => { throw Error('Storage unavailable'); };
assert.doesNotThrow(() => setTheme('ocean'));
assert.equal(themePreference(), 'ocean');
console.log(`Theme picker passed: ${THEMES.length} choices, persistence, legacy light/dark/system values and toggle`);

// Hands-free REC toggle: it lives in the chat header (not the composer), shows only on the Chat page, switches its
// Start/Stop name with the session, blinks only while active, keeps a steady dot under reduced motion, and the header
// keeps no appearance button (the light/dark choice lives in Profile > General).
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { bindHandsfreeUi } from '../web/handsfree-ui.js';
import { contrast, parseBlocks, readCss, themeDeclarations, tokens, webDir } from './theme_palette_lib.mjs';

const toolsDir = dirname(fileURLToPath(import.meta.url));
const read = path => readFileSync(join(toolsDir, '..', path), 'utf8');
const index = read('web/index.html');
const views = read('web/views.js');
const app = read('web/app.js');
const css = read('web/handsfree.css');

// Markup: one REC toggle, in the header area, and no appearance button or composer toggle.
const toggles = index.match(/<button[^>]*id="handsfree-toggle"[^>]*>/g) ?? [];
assert.equal(toggles.length, 1, 'exactly one hands-free toggle in the page shell');
assert.match(toggles[0], /class="handsfree-rec"/, 'the toggle uses the REC button style');
assert.match(toggles[0], /aria-pressed="false"/, 'the toggle starts unpressed');
assert.match(toggles[0], /aria-label="Start hands-free"/, 'the toggle starts with the Start name');
assert.doesNotMatch(index, /id="theme"|appearance-toggle/, 'the header has no appearance button');
assert.doesNotMatch(views, /id="handsfree-toggle"/, 'the composer has no hands-free toggle');
assert.doesNotMatch(views, /handsfree-toggle/, 'no composer markup refers to the old toggle');

// Visibility: shown only on the Chat page, through the same shell routine that sets the chat mode switch.
assert.match(app, /document\.querySelector\('#handsfree-toggle'\)\.hidden=current!=='chat';/, 'hidden outside the Chat page');

// Motion: the blink runs only while pressed, and reduced motion keeps a steady filled dot.
assert.match(css, /\.handsfree-rec\[aria-pressed=true\] \.handsfree-rec-dot\{[^}]*animation:handsfree-rec-blink/, 'active dot blinks');
const reduced = /@media \(prefers-reduced-motion:reduce\)\{([\s\S]*?)\}\s*$/m.exec(css);
assert.ok(reduced, 'reduced-motion block exists');
assert.match(reduced[1], /\.handsfree-rec\[aria-pressed=true\] \.handsfree-rec-dot\{[^}]*animation:none/, 'reduced motion stops the blink');
assert.doesNotMatch(css, /\.handsfree-toggle/, 'the composer toggle styles are gone');

// Contrast: the REC red is a non-text graphic and must reach 3:1 on both surfaces in every theme.
const themes = themeDeclarations([...parseBlocks(readCss('palette.css')), ...parseBlocks(readCss('themes.css'))]);
for (const [id, declarations] of themes) {
  const values = tokens(declarations);
  for (const surface of ['bg', 'panel']) {
    const ratio = contrast(values.get('rec'), values.get(surface));
    assert.ok(ratio >= 3, `${id}: REC on ${surface} is ${ratio.toFixed(2)}:1, needs 3:1`);
  }
}

// Behaviour: the bound toggle reflects the session in its name and pressed state, and detaches cleanly.
class FakeElement {
  constructor(id) { this.id = id; this.attributes = {}; this.listeners = {}; this.hidden = false; this.textContent = ''; this.title = ''; this.style = { setProperty() {} }; }
  setAttribute(key, value) { this.attributes[key] = String(value); }
  addEventListener(type, handler) { (this.listeners[type] ??= new Set()).add(handler); }
  removeEventListener(type, handler) { this.listeners[type]?.delete(handler); }
  click(event = { isTrusted: true }) { for (const handler of this.listeners.click ?? []) handler(event); } // a genuine click unless a test says otherwise
}
const elements = Object.fromEntries(['handsfree-toggle', 'handsfree-panel', 'handsfree-stop', 'handsfree-state', 'handsfree-level',
  'handsfree-transcript', 'handsfree-notice'].map(id => [id, new FakeElement(id)]));
const changes = [];
if (typeof globalThis.CustomEvent !== 'function') globalThis.CustomEvent = class { constructor(type, init = {}) { this.type = type; this.detail = init.detail; } };
const root = {
  visibilityState: 'visible', getElementById: id => elements[id] ?? null,
  addEventListener() {}, removeEventListener() {}, dispatchEvent(event) { changes.push(event); return true; },
};
let snapshot = { active: false, state: 'idle' };
const listeners = new Set();
const controller = {
  active: () => snapshot.active, stop() { snapshot = { ...snapshot, active: false, state: 'idle' }; emit(); },
  subscribe(listener) { listeners.add(listener); listener(snapshot); return () => listeners.delete(listener); },
};
const emit = () => { for (const listener of listeners) listener(snapshot); };
let starts = 0;
const cleanup = bindHandsfreeUi({ controller, start: async () => { starts++; snapshot = { active: true, state: 'listening' }; emit(); }, root });
const toggle = elements['handsfree-toggle'];
assert.equal(toggle.attributes['aria-label'], 'Start hands-free', 'idle name');
assert.equal(toggle.title, 'Start hands-free', 'idle title');
assert.equal(toggle.attributes['aria-pressed'], 'false');
toggle.click({ isTrusted: false });
assert.equal(starts, 0, 'a script-dispatched click on idle never starts capture');
toggle.click();
assert.equal(starts, 1, 'a genuine click on idle starts');
assert.deepEqual(changes.at(-1).detail, { active: true, state: 'listening' }, 'the change is announced as handsfree-change');
assert.equal(toggle.attributes['aria-label'], 'Stop hands-free', 'active name');
assert.equal(toggle.title, 'Stop hands-free', 'active title');
assert.equal(toggle.attributes['aria-pressed'], 'true', 'active is pressed');
toggle.click();
assert.equal(snapshot.active, false, 'a click on active stops');
assert.deepEqual(changes.at(-1).detail, { active: false, state: 'idle' }, 'the stop is announced too');
assert.equal(toggle.attributes['aria-label'], 'Start hands-free', 'the name returns to Start');
cleanup();
assert.equal(listeners.size, 0, 'cleanup unsubscribes from the controller');
assert.equal(toggle.listeners.click?.size ?? 0, 0, 'cleanup removes the click listener');
console.log('Hands-free REC checks passed: genuine click starts, programmatic click refused, handsfree-change announced, header toggle, Chat-only visibility, blink with reduced-motion fallback, aria-label switching, REC contrast');

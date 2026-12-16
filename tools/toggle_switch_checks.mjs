// Toggle switch helper and its CSS contract: a real checkbox with role=switch, the label left and the switch right,
// click and Space both change it, a disabled switch ignores input, and the track, thumb, 44 px row and reduced
// motion are in web/toggle-switch.css.
import assert from 'node:assert/strict';
import { installFakeDocument } from './fake_dom_lib.mjs';
import { parseBlocks, readCss } from './theme_palette_lib.mjs';

installFakeDocument();
const { toggleSwitch } = await import('../web/toggle-switch.js');

const changes = [];
const row = toggleSwitch({ label: 'Calendar', checked: false, onChange: checked => changes.push(checked) });
const input = row.querySelector('input');
assert.equal(row.tagName, 'LABEL', 'the row is a label, so the whole row is the hit target');
assert.equal(row.children[0].textContent, 'Calendar', 'the label text sits left of the switch');
assert.equal(row.children[1], input, 'the switch sits right of the text');
assert.equal(input.type, 'checkbox');
assert.equal(input.getAttribute('role'), 'switch', 'the control is announced as a switch');
assert.equal(input.getAttribute('aria-label'), 'Calendar', 'aria-label defaults to the visible label');
assert.equal(input.checked, false, 'checked reflects the initial state');

input.click();
assert.deepEqual(changes, [true], 'a click changes the state and reports the new value');
assert.equal(input.checked, true);
input.press(' ');
assert.deepEqual(changes, [true, false], 'Space toggles like a click');
assert.equal(input.checked, false);
row.click();
assert.deepEqual(changes, [true, false, true], 'a click on the row reaches the switch');

const named = toggleSwitch({ label: 'Enabled', checked: true, ariaLabel: 'Enabled: docs' });
assert.equal(named.querySelector('input').getAttribute('aria-label'), 'Enabled: docs', 'ariaLabel names a switch whose label repeats');
assert.doesNotThrow(() => named.querySelector('input').click(), 'a switch without onChange still toggles');
const scoped = toggleSwitch({ id: 'history-enabled', ariaLabel: 'Save chat history', checked: true });
assert.equal(scoped.querySelector('input').id, 'history-enabled', 'id is set on the switch, for the page and its checks');
assert.equal(scoped.children[0].textContent, '', 'an empty label leaves only the switch in its row');
assert.equal(scoped.children.at(-1), scoped.querySelector('input'), 'the switch is the last child, at the right edge of the row');
const versionsRow = toggleSwitch({ id: 'history-export-versions', label: 'Include other versions', checked: true, disabled: true });
assert.equal(versionsRow.children[0].textContent, 'Include other versions', 'a labelled row starts with its text');
assert.equal(versionsRow.children.at(-1), versionsRow.querySelector('input'), 'a labelled row ends with its switch');
const rich = document.createElement('span'); rich.textContent = 'docs-tool';
const richRow = toggleSwitch({ label: rich, ariaLabel: 'docs-tool' });
assert.equal(richRow.children[0].children[0], rich, 'a node label is placed inside the text, as given');
assert.equal(richRow.querySelector('input').getAttribute('aria-label'), 'docs-tool', 'a node label needs its own aria-label');

const locked = toggleSwitch({ label: 'Location', checked: true, disabled: true, onChange: () => changes.push('locked') });
const lockedInput = locked.querySelector('input');
assert.equal(lockedInput.disabled, true, 'disabled is passed to the control');
assert.equal(locked.className, 'toggle-row is-disabled', 'the row is styled as disabled');
lockedInput.click();
lockedInput.press(' ');
locked.click();
assert.equal(lockedInput.checked, true, 'a disabled switch ignores click, Space and row clicks');
assert.equal(changes.includes('locked'), false, 'a disabled switch reports no change');

// CSS contract: a track drawn with appearance:none and a ::before thumb, the 44 px row, focus left to styles.css, reduced motion.
const css = readCss('toggle-switch.css');
const blocks = parseBlocks(css);
const declarations = selector => blocks.find(block => block.selector === selector)?.declarations;
assert.equal(declarations('.toggle-row input[role=switch]')?.get('appearance'), 'none', 'the native track is replaced');
assert.ok(declarations('.toggle-row input[role=switch]::before')?.has('content'), 'the thumb is a ::before pseudo-element');
assert.equal(declarations('.toggle-row')?.get('min-height'), 'var(--touch-min)', 'the row is at least the 44 px touch target');
assert.equal(declarations('.toggle-row input[role=switch]:checked')?.get('background'), 'var(--toggle-on)', 'the on track is the fixed green');
assert.equal(declarations('.toggle-row input[role=switch]::before')?.get('width'), '27px', 'the thumb is 27 px');
assert.equal(declarations('.toggle-row input[role=switch]')?.get('width'), '51px', 'the track is 51 px wide');
assert.match(css, /@media \(prefers-reduced-motion: reduce\)/, 'reduced motion removes the transitions');
// A switch that replaces a settings-row control keeps the text left and the switch at the right edge, also when the row wraps.
assert.equal(declarations('.settings-row > .toggle-row')?.get('flex'), '0 0 auto', 'the switch of a settings row does not grow or shrink');
assert.equal(declarations('.settings-row:has(> .toggle-row) > :not(.toggle-row)')?.get('min-width'), '0', 'the text of a settings row gives way before the switch wraps');
// Literal colours are allowed only as the two custom properties of the row (the fixed on green and the white thumb).
assert.doesNotMatch(css.replace(/\.toggle-row \{[^}]*\}/, ''), /#[0-9a-f]{3,8}\b/i, 'colours other than the row custom properties are theme variables');
assert.doesNotMatch(css, /outline\s*:\s*(none|0)\b/, 'the switch keeps the focus ring from styles.css');
console.log('Toggle switch checks passed: role=switch with aria-label, click, Space and row clicks, disabled state, CSS track and thumb contract');

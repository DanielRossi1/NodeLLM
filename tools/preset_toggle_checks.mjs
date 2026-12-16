// Preset switches: each is a toggle row whose id is scoped to its model, labelled by its visible text, and checked as saved.
import assert from 'node:assert/strict';
import { installFakeDocument } from './fake_dom_lib.mjs';

installFakeDocument();
const { presetToggle } = await import('../web/checkbox-row.js');

const row = presetToggle('abc', 'streaming', 'Storage streaming: <b>slow</b>', true);
const input = row.querySelector('input');
assert.equal(row.tagName, 'LABEL', 'the whole row is the hit target');
assert.equal(input.id, 'preset-abc-streaming', 'the switch id is scoped to the model and the setting');
assert.equal(input.type, 'checkbox');
assert.equal(input.getAttribute('role'), 'switch', 'the preset setting is announced as a switch');
assert.equal(input.getAttribute('aria-label'), 'Storage streaming: <b>slow</b>', 'the switch is named by its visible text');
assert.equal(input.checked, true, 'the saved value is shown');
assert.equal(row.children[0].tagName, 'SPAN');
assert.equal(row.children[0].textContent, 'Storage streaming: <b>slow</b>', 'the visible text is never parsed as HTML');
assert.equal(row.children[1], input, 'the switch sits right of its text');
assert.equal(presetToggle('abc', 'automatic', 'x', false).querySelector('input').checked, false, 'an unset setting is off');
console.log('Preset toggle checks passed: model-scoped switch ids, role=switch named by the visible text, saved state');

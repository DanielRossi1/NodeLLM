// Preset checkboxes: each visible text is the accessible label of its input (label htmlFor, id bound, text not HTML).
import assert from 'node:assert/strict';

class Node {
  constructor(tag) { this.tagName = tag; this.children = []; this.className = ''; this.textContent = ''; this.htmlFor = ''; this.id = ''; this.type = ''; this.checked = false; }
  append(...nodes) { this.children.push(...nodes); }
}
globalThis.document = { createElement: tag => new Node(tag) };
const { checkboxInput, checkboxRow } = await import('../web/checkbox-row.js');

const input = checkboxInput('preset-x-streaming', true);
assert.equal(input.type, 'checkbox');
assert.equal(input.id, 'preset-x-streaming');
assert.equal(input.checked, true);
const row = checkboxRow(input, 'Storage streaming: <b>slow</b>');
assert.equal(row.tagName, 'label');
assert.equal(row.htmlFor, input.id, 'the label is bound to the checkbox');
assert.equal(row.children[0], input, 'the checkbox is inside its label');
assert.equal(row.children[1].tagName, 'span');
assert.equal(row.children[1].textContent, 'Storage streaming: <b>slow</b>', 'the visible text is the caption, never parsed as HTML');
assert.equal(row.className, 'preset-automatic');
console.log('Checkbox row checks passed: each preset checkbox is labelled by its visible text');

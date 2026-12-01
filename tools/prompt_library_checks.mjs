import assert from 'node:assert/strict';

class Element {
  constructor(tag) { this.tag = tag; this.children = []; this.textContent = ''; }
  append(...nodes) { this.children.push(...nodes); }
  buttons() { return this.children.flatMap(child => child.tag === 'button' ? [child] : child.buttons ? child.buttons() : []); }
}
const events = [];
globalThis.document = { createElement: tag => new Element(tag) };
globalThis.CustomEvent = class { constructor(type, init) { this.type = type; this.detail = init.detail; } };
globalThis.window = { dispatchEvent: event => events.push(event) };
const { card, use, mergeParameters } = await import('../web/prompt-library.js');

const plain = { id: 'a', title: '<b>Saluto</b>', text: 'Ciao!' };
const preset = { id: 'b', title: 'Breve', text: 'x'.repeat(200), parameters: { temperature: 0.2, maximumTokens: 64, thinkingEffort: 'low' } };
const calls = [];
const actions = Object.fromEntries(['use', 'edit', 'remove'].map(name => [name, item => calls.push(`${name}:${item.id}`)]));
const first = card(plain, actions);
assert.equal(first.children[0].textContent, '<b>Saluto</b>', 'Titles are text, never markup');
assert.deepEqual(first.buttons().map(button => button.textContent), ['Use in chat', 'Edit', 'Delete']);
first.buttons()[2].onclick();
assert.deepEqual(calls, ['remove:a']);
const second = card(preset, actions);
assert.ok(second.children[1].textContent.endsWith('…') && second.children[1].textContent.length === 161);
assert.equal(second.children[2].textContent, 'Preset: temperature 0.2 · 64 token · effort low');
use(plain); use(preset);
assert.deepEqual(events.map(event => [event.type, event.detail.presetId, event.detail.text.length]), [['nodellm:use-prompt', null, 5], ['nodellm:use-prompt', 'b', 200]]);
assert.deepEqual(card(plain, { ...actions, use: null }).buttons().map(button => button.textContent), ['Edit', 'Delete'], 'No use button without the chat hook');
// thinkingEffort "auto" and API-only parameters render and survive an edit of the visible fields.
const api = { id: 'c', title: 'API', text: 't', parameters: { thinkingEffort: 'auto', topP: 0.8, seed: 7 } };
assert.equal(card(api, actions).children[2].textContent, 'Preset: effort auto · topP 0.8 · seed 7');
assert.deepEqual(mergeParameters(api.parameters, { temperature: '0.3', maximumTokens: '', thinkingEffort: 'auto' }), { topP: 0.8, seed: 7, temperature: 0.3, thinkingEffort: 'auto' });
assert.deepEqual(mergeParameters({ temperature: 0.5, seed: 1 }, { temperature: '', maximumTokens: '', thinkingEffort: '' }), { seed: 1 }, 'Clearing a visible field removes only that field');
assert.equal(mergeParameters(null, { temperature: '', maximumTokens: '', thinkingEffort: '' }), undefined);
console.log('Prompt library checks passed: text-only rendering, actions, preset summary, draft event without sending');

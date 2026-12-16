// Chat empty state: image-generation wording while an image model is loaded, the original text for the no-model case.
import assert from 'node:assert/strict';
import * as generation from '../web/image-generation.js';
import { paintEmptyState } from '../web/chat-empty-state.js';

const nodes = { h2: { textContent: '' }, note: { textContent: '' } };
globalThis.document = { querySelector: selector => ({ '#welcome h2': nodes.h2, '#chat-empty-note': nodes.note })[selector] ?? null };
globalThis.location = { origin: 'https://nodellm.local' }; // the phone (master) origin: Back to text chat is offered

generation.set({ models: [], imageModel: null });
paintEmptyState(false);
assert.equal(nodes.h2.textContent, 'How can I help?', 'no model keeps the original heading');
assert.equal(nodes.note.textContent, 'Load a model from the Models page to get started.', 'no model keeps the original note');

generation.set({ models: [], imageModel: { id: 'sd15', name: 'SD 1.5', family: 'sd1' } });
paintEmptyState(false);
assert.equal(nodes.h2.textContent, 'Describe an image to generate it.', 'image model: image heading');
assert.doesNotMatch(nodes.note.textContent, /Load a model/, 'image model: no text-model prompt');
assert.match(nodes.note.textContent, /Options/, 'hint names Options');
assert.match(nodes.note.textContent, /Back to text chat/, 'master hint names Back to text chat');

globalThis.location = { origin: 'https://lan.example' };
paintEmptyState(false);
assert.match(nodes.note.textContent, /node owner/, 'LAN clients are told the owner switches models');
assert.doesNotMatch(nodes.note.textContent, /Back to text chat/, 'LAN clients are not offered Back to text chat');

generation.set({ models: [], imageModel: null });
paintEmptyState(true);
assert.equal(nodes.h2.textContent, 'How can I help?');
assert.equal(nodes.note.textContent, '', 'a ready text model shows no note');
console.log('Image empty state checks passed: image heading and hints, owner-only Back hint, original text without a model');

// Chat kind paths in the web client: every way a chat that starts with an image prompt could be kept, adopted or shown as text.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {kindOf, isImageRow, IMAGE_NOTES} from '../web/chat-kind.js';
import {outcomeRecord} from '../web/image-run.js';
import {kindCounts, kindLabel, pillState} from '../web/history-kind.js';
import * as history from '../web/chat-history.js';

globalThis.window = {};

// Image prompt in an empty chat that was opened in text mode (no image model loaded at that time): the image prompt adopts the image kind.
history.reset();
assert.equal(history.claim('text', true), true, 'the empty chat starts as a text chat');
assert.equal(history.claim('image', true), true, 'an image prompt in the still-empty chat makes it an image chat');
assert.equal(history.chatKind(), 'image');

// Image chat started in image mode: a text send cannot take it while it has messages.
history.reset();
assert.equal(history.claim('image', true), true);
assert.equal(history.claim('text', false), false, 'a non-empty image chat refuses a text exchange');
assert.equal(history.chatKind(), 'image', 'the refused text exchange does not change the kind');

// Image mode, empty chat, then a text send: the empty unsaved chat adopts the text kind. The composer is hidden while an
// image chat is open, so this is not reachable from the composer; it is pinned so a change to the adoption rule is deliberate.
history.reset();
assert.equal(history.claim('image', true), true);
assert.equal(history.claim('text', true), true, 'an empty unsaved chat adopts the kind of its first exchange');
assert.equal(history.chatKind(), 'text');

// A non-empty chat without a stored kind is text: an image exchange cannot claim it, a text exchange joins it.
history.reset();
assert.equal(history.claim('image', false), false, 'a non-empty chat without a kind is text: an image exchange cannot claim it');
assert.equal(history.chatKind(), 'text');
history.reset();
assert.equal(history.claim('text', false), true, 'a text exchange joins a non-empty chat without a kind');
// While a search runs the kind pills are not pressed (the search ignores the filter) and are disabled; a plain browse presses the saved filter.
assert.deepEqual(pillState('image', 'image', true), {pressed: false, disabled: true}, 'a search shows no pressed pill');
assert.deepEqual(pillState('image', 'image', false), {pressed: true, disabled: false}, 'a plain browse presses the active filter');
assert.deepEqual(pillState('text', 'image', false), {pressed: false, disabled: false});
// Drawer entries without a kind (an older response) are shown as text: the documented default, pinned here.
assert.equal(kindOf({title: 'Pictures without a kind'}), 'text');
assert.equal(kindLabel({title: 'Pictures without a kind'}), 'Text chat');
assert.deepEqual(kindCounts([{id: 'p', title: 'Pictures', kind: 'image'}, {id: 'q', title: 'Pictures without a kind'}], false, '', []), {all: 2, text: 1, image: 1});

// Image evidence in a stored row: a pending answer counts; a settled failure does not, as on the node. A text chat never
// gains an image kind from an error row, and a failed image chat keeps its kind only through the node's stored kind.
assert.equal(isImageRow({type: 'assistant', imageJob: true, complete: false, jobId: 'j'}), true, 'a pending answer is image evidence');
assert.equal(isImageRow({type: 'error', text: 'Image generation was interrupted.'}), false, 'a settled failure without the note marker is not image evidence (wording alone never counts)');
assert.equal(isImageRow({type: 'error', text: 'Image generation was interrupted.', imageNote: true}), true, 'a settled failure with the note marker is image evidence');
assert.equal(isImageRow({type: 'error', text: 'Model unavailable.', imageNote: true}), true, 'the marker, not the text, decides');
assert.equal(isImageRow({type: 'assistant', text: 'I cannot generate images here.', complete: true}), false, 'a text reply is not image evidence');

// The image notes are one list in each runtime: the node's ImageNotes constants and the web IMAGE_NOTES must agree, and the
// web run writes its settle notes from that list instead of literals.
const imageNotesSource = readFileSync(new URL('../gateway/src/main/kotlin/nodellm/gateway/ImageNotes.kt', import.meta.url), 'utf8');
const nodeNotes = [...imageNotesSource.matchAll(/const val \w+ = "((?:[^"\\]|\\.)*)"/g)].map(match => match[1]);
assert.deepEqual([...nodeNotes].sort(), Object.values(IMAGE_NOTES).sort(), 'ImageNotes.kt and IMAGE_NOTES list the same notes');
const asRecord = (type, text, fields = {}) => ({type, text, ...fields});
assert.equal(outcomeRecord({state: 'CANCELLED'}, asRecord).text, IMAGE_NOTES.stopped, 'a stopped run without an error writes the stop note');
assert.equal(outcomeRecord({state: 'INTERRUPTED'}, asRecord).text, IMAGE_NOTES.interrupted);
assert.equal(outcomeRecord({state: 'COMPLETED'}, asRecord).text, IMAGE_NOTES.noImage);
for (const result of [{state: 'CANCELLED'}, {state: 'INTERRUPTED'}, {state: 'COMPLETED'}, {state: 'FAILED', error: 'Out of memory.'}]) {
  const outcome = outcomeRecord(result, asRecord);
  assert.equal(outcome.type, 'error');
  assert.equal(outcome.imageNote, true, `a settled image run marks its ${result.state} note as image evidence`);
}
assert.ok(!/Image generation /.test(readFileSync(new URL('../web/image-run.js', import.meta.url), 'utf8')), 'image-run.js takes its notes from IMAGE_NOTES');

console.log('History kind path checks passed: image prompt adoption, refused text exchange, pinned adoption rule, default text for kind-less entries, image evidence');

// Voice messages (Profile > Personalization, docs/speech.md "Voice messages"): a finished dictation either goes into the
// message box (default) or is submitted at once through the composer's own submit. Fake transport and DOM; no network.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { voiceSend } from '../web/voice-send.js';
import { bindDictation } from '../web/dictation-ui.js';
import { DICTATION_MESSAGES } from '../web/dictation-errors.js';

const flush = () => new Promise(resolve => setTimeout(resolve, 0));
const settle = async () => { for (let i = 0; i < 5; i++) await flush(); };

assert.equal(voiceSend.current(), false, 'off until a preference is loaded');
assert.equal(await voiceSend.load(), false, 'signed out: off and no request');
await assert.rejects(() => voiceSend.save('yes'), /must be on or off/, 'a non-boolean is refused before any request');

/**
 * One composer with a locked recording. `stop` decides what the transcription returns (text, or a rejection when a function throws).
 * Returns the handles the scenarios drive: press (Enter starts a locked recording), done (the check button), discard (the trash button).
 */
function composer({ sendsAtOnce, stop, typed = '', caret } = {}) {
  const handlers = {}, nodes = {};
  const node = id => ({
    id, hidden: false, disabled: false, dataset: {}, title: '', attrs: {}, style: { setProperty() {} }, textContent: '', value: '',
    selectionStart: 0, selectionEnd: 0, submits: 0,
    setAttribute(name, value) { this.attrs[name] = value; },
    addEventListener(type, listener) { (handlers[id + ':' + type] ??= []).push(listener); },
    removeEventListener() {}, dispatchEvent(event) { this.events = [...(this.events ?? []), event.type]; }, focus() {}, setSelectionRange() {},
    requestSubmit() { this.submits += 1; this.valueAtSubmit = this.value; },
  });
  for (const [selector, id] of [['#dictate', 'mic'], ['#composer', 'composer'], ['#prompt', 'prompt'], ['#dictation-bar', 'bar'],
    ['#dictation-live', 'live'], ['#dictation-done', 'done'], ['#dictation-trash', 'trash']]) nodes[selector] = node(id);
  nodes['#composer'].requestSubmit = () => { nodes['#composer'].submits += 1; nodes['#composer'].valueAtSubmit = nodes['#prompt'].value; };
  nodes['#prompt'].value = typed;
  nodes['#prompt'].selectionStart = nodes['#prompt'].selectionEnd = caret ?? typed.length;
  const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener() {}, removeEventListener() {} };
  const calls = [], notes = [];
  const transport = {
    kind: 'fake', availability: () => ({ ok: true, reason: '' }), query() {},
    start: async () => { calls.push('start'); },
    stop: async () => { calls.push('stop'); return typeof stop === 'function' ? stop() : stop; },
    cancel: () => calls.push('cancel'), onLevel: () => () => {}, onFailure: () => () => {}, onChange: () => () => {},
  };
  const dispose = bindDictation({ openLogin() {}, note: text => notes.push(text), root, transport, language: () => 'en', connected: () => true, sendsAtOnce: () => (typeof sendsAtOnce === 'function' ? sendsAtOnce() : sendsAtOnce), setTimer: () => 0, clearTimer() {} });
  const fire = (id, type, event = {}) => { for (const listener of handlers[id + ':' + type] ?? []) listener({ preventDefault() {}, isTrusted: true, ...event }); };
  return {
    input: nodes['#prompt'], composer: nodes['#composer'], live: nodes['#dictation-live'], calls, notes,
    startWithEnter: async () => { fire('mic', 'keydown', { key: 'Enter', repeat: false }); await settle(); },
    done: async () => { fire('done', 'click'); await settle(); },
    discard: async () => { fire('trash', 'click'); await settle(); },
    dispose,
  };
}

// Off (default): the transcript goes into the empty box, is never sent, and is announced for review.
{
  const c = composer({ sendsAtOnce: false, stop: 'hello there' });
  await c.startWithEnter(); await c.done();
  assert.equal(c.input.value, 'hello there', 'off: the transcript is in the message box');
  assert.equal(c.composer.submits, 0, 'off: nothing is sent');
  assert.match(c.live.textContent, /Review it and send/, 'off: announced for review');
  c.dispose();
}
// Off with typed text: the transcript is inserted at the caret, as before.
{
  const c = composer({ sendsAtOnce: false, stop: 'world', typed: 'hello', caret: 5 });
  await c.startWithEnter(); await c.done();
  assert.equal(c.input.value, 'hello world', 'off: inserted at the caret with a space');
  assert.equal(c.composer.submits, 0, 'off: typed text is not sent either');
  c.dispose();
}
// On: the transcript is sent at once through the composer's own submit, with the box already holding it.
{
  const c = composer({ sendsAtOnce: true, stop: 'send this' });
  await c.startWithEnter(); await c.done();
  assert.equal(c.composer.submits, 1, 'on: one submit through the composer');
  assert.equal(c.composer.valueAtSubmit, 'send this', 'on: the submit reads the transcript');
  assert.equal(c.input.value, 'send this', 'on: the box holds what was sent until the chat clears it');
  assert.match(c.live.textContent, /Voice message sent/, 'on: announced as sent');
  c.dispose();
}
// On with typed text: the transcript is appended after it and the combined text is sent.
{
  const c = composer({ sendsAtOnce: true, stop: 'and this', typed: 'Please check ' });
  await c.startWithEnter(); await c.done();
  assert.equal(c.composer.valueAtSubmit, 'Please check and this', 'on: appended to typed text, one space');
  assert.equal(c.composer.submits, 1);
  c.dispose();
}
// On: an empty transcript sends nothing and shows the existing no-speech message.
{
  const c = composer({ sendsAtOnce: true, stop: '   ' });
  await c.startWithEnter(); await c.done();
  assert.equal(c.composer.submits, 0, 'empty transcript: nothing is sent');
  assert.equal(c.input.value, '', 'empty transcript: the box is untouched');
  assert.equal(c.notes.at(-1), DICTATION_MESSAGES.NO_SPEECH, 'empty transcript: the existing no-speech note is shown');
  c.dispose();
}
// On: a failed transcription sends nothing; the box keeps what was typed.
{
  const c = composer({ sendsAtOnce: true, stop: () => { throw new Error('engine down'); }, typed: 'draft' });
  await c.startWithEnter(); await c.done();
  assert.equal(c.composer.submits, 0, 'failed transcription: nothing is sent');
  assert.equal(c.input.value, 'draft', 'failed transcription: typed text is kept');
  c.dispose();
}
// Cancel (trash) never sends, in either mode, and never asks for a transcript.
for (const sendsAtOnce of [false, true]) {
  const c = composer({ sendsAtOnce, stop: 'should not arrive', typed: 'keep me' });
  await c.startWithEnter(); await c.discard();
  assert.equal(c.composer.submits, 0, `cancel (${sendsAtOnce}): nothing is sent`);
  assert.equal(c.input.value, 'keep me', `cancel (${sendsAtOnce}): the box is untouched`);
  assert.ok(!c.calls.includes('stop'), `cancel (${sendsAtOnce}): no transcription is requested`);
  assert.ok(c.calls.includes('cancel'), `cancel (${sendsAtOnce}): the recording is cancelled`);
  c.dispose();
}
// The mode is read when the transcript arrives: switching it while recording decides the outcome.
{
  let mode = false;
  const c = composer({ sendsAtOnce: () => mode, stop: 'late switch' });
  await c.startWithEnter(); mode = true; await c.done();
  assert.equal(c.composer.submits, 1, 'switched on during the recording: the transcript is sent');
  c.dispose();
}

// Preference wiring: the settings row, the helper text, the toggle id, the save path and the server field.
const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const settings = read('web/personal-settings.js'), ui = read('web/dictation-ui.js'), kotlin = read('gateway/src/main/kotlin/nodellm/gateway/PersonalProfile.kt');
assert.match(settings, /<h3>Send voice messages right away<\/h3><p>Off: the transcript goes into the message box so you can edit it first\.<\/p>/, 'label and helper text');
assert.match(settings, /toggleSwitch\(\{ id: 'voice-send', ariaLabel: 'Send voice messages right away', onChange: saveVoiceSend \}\)/, 'toggle switch, reused component');
assert.match(settings, /data-preference-panel="personalization" hidden><div><h3>Send voice messages right away/, 'in the Personalization section');
assert.match(settings, /voiceSend\.save\(voiceSendInput\.checked\)/, 'saves through the per-user preference');
assert.match(ui, /sendsAtOnce = \(\) => voiceSend\.current\(\)/, 'the dictation reads the preference at transcript time');
assert.match(ui, /composer\.requestSubmit\?\.\(\)/, 'sending uses the composer submit (the Send path)');
assert.match(kotlin, /val booleans=setOf\("historyEnabled","sendVoiceMessages"\)/, 'server accepts the boolean preference');
assert.equal(read('web/dictation-controller.js').includes('never sends'), false, 'controller comment no longer claims it never sends');

console.log('voice send checks passed');

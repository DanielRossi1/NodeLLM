// Composer dictation: gesture state machine, controller effects, both transports (fakes), button roles and markup.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createDictationMachine, insertTranscript, recordingCap, DICTATION_LIMITS, SHORT_PRESS_HINT } from '../web/dictation-machine.js';
import { createDictation } from '../web/dictation-controller.js';
import { createAppTransport, createBrowserTransport, nodeTranscribe, nodeWarm, WARM_MIN_GAP_MS, APP_UNAVAILABLE_REASON } from '../web/dictation-transport.js';
import { DictationError, DICTATION_MESSAGES, fromNode, fromPhone, speechUnavailableText } from '../web/dictation-errors.js';
import { roleOf, micPressEngages, sync as syncComposerAction } from '../web/composer-action.js';
import { formatElapsed, bindDictation, isUserGesture, STARTING_RETRY_LIMIT, STARTING_RETRY_MS } from '../web/dictation-ui.js';

const types = effects => effects.map(effect => effect.type);
const L = DICTATION_LIMITS;

// Machine: hold, then release after the short-press threshold transcribes.
{
  const m = createDictationMachine();
  assert.deepEqual(types(m.press(0, 200, 300)), ['start']); assert.equal(m.state(), 'holding');
  assert.deepEqual(m.press(1), [], 'a second press while recording is ignored');
  assert.deepEqual(types(m.release(1000)), ['drag', 'stop']); assert.equal(m.state(), 'transcribing');
  assert.deepEqual(m.transcript('hello world'), [{ type: 'insert', text: 'hello world' }]); assert.equal(m.state(), 'idle');
}
// Short press: nothing recorded, hint shown.
{
  const m = createDictationMachine(); m.press(0, 0, 0);
  const effects = m.release(L.shortPressMs - 1);
  assert.deepEqual(effects, [{ type: 'cancel' }, { type: 'hint', text: SHORT_PRESS_HINT }]); assert.equal(m.state(), 'idle');
  assert.equal(SHORT_PRESS_HINT, 'Hold to record, release to stop');
}
// Slide left past the threshold cancels; a smaller slide only reports progress; release after cancel does nothing.
{
  const m = createDictationMachine(); m.press(0, 300, 300);
  const progress = m.move(300 - L.cancelDistance / 2, 300)[0];
  assert.equal(progress.type, 'drag'); assert.ok(Math.abs(progress.cancel - 0.5) < 1e-9);
  assert.deepEqual(types(m.move(300 - L.cancelDistance, 300)), ['cancel', 'drag']); assert.equal(m.state(), 'idle');
  assert.deepEqual(m.release(5000), []);
}
// Slide up locks: recording continues without the finger; release does not stop it; done transcribes.
{
  const m = createDictationMachine(); m.press(0, 300, 300);
  m.move(300, 300 - L.lockDistance); assert.equal(m.state(), 'locked');
  assert.deepEqual(m.release(2000), [], 'releasing a locked recording keeps it'); assert.equal(m.state(), 'locked');
  assert.deepEqual(types(m.done()), ['stop']); assert.equal(m.state(), 'transcribing');
}
// Locked + trash discards; keyboard toggle starts a locked recording and a second toggle transcribes.
{
  const m = createDictationMachine(); m.toggleLocked(0); assert.equal(m.state(), 'locked');
  assert.deepEqual(types(m.discard()), ['cancel', 'drag']); assert.equal(m.state(), 'idle');
  m.toggleLocked(0); assert.deepEqual(types(m.toggleLocked(10)), ['stop']); assert.equal(m.state(), 'transcribing');
  assert.deepEqual(m.toggleLocked(20), [], 'no toggling while transcribing');
}
// Cap: auto-stop at the maximum length in held and locked recordings. The default is the phone's own 60 s cap.
{
  const m = createDictationMachine(); m.press(0);
  assert.deepEqual(m.tick(59999), []); assert.deepEqual(types(m.tick(60000)), ['drag', 'capped', 'stop']); assert.equal(m.state(), 'transcribing');
  const locked = createDictationMachine(); locked.toggleLocked(0); assert.deepEqual(types(locked.tick(L.maxRecordingMs)), ['drag', 'capped', 'stop']);
  assert.equal(L.maxRecordingMs, 60000, 'the page never outlasts the phone cap (60 s)');
  const lowered = createDictationMachine(); lowered.press(0); assert.deepEqual(types(lowered.tick(30000, 30000)), ['drag', 'capped', 'stop'], 'an explicit cap is used');
  assert.deepEqual(createDictationMachine().phoneEnded(), [], 'phone ended while idle: nothing');
  const ended = createDictationMachine(); ended.press(0); assert.deepEqual(types(ended.phoneEnded()), ['drag', 'capped', 'stop']); assert.equal(ended.state(), 'transcribing');
  assert.deepEqual(ended.transcript('from phone'), [{ type: 'insert', text: 'from phone' }]);
}
// Effective cap: the page cap, lowered by a positive phone limit only.
assert.equal(recordingCap(60000, undefined), 60000); assert.equal(recordingCap(60000, null), 60000); assert.equal(recordingCap(60000, 0), 60000);
assert.equal(recordingCap(60000, 90000), 60000, 'a phone limit above the page cap does not raise it'); assert.equal(recordingCap(60000, 30000), 30000, 'a phone limit lowers the cap');
assert.equal(recordingCap(60000, Number.NaN), 60000);
// Interrupts (pointercancel) discard; failures and empty transcripts report errors and return to idle.
{
  const m = createDictationMachine(); m.press(0); assert.deepEqual(types(m.interrupt()), ['cancel', 'drag']); assert.equal(m.state(), 'idle');
  m.press(0); m.release(1000); const failure = m.transcriptionFailed(new DictationError('STT_UNAVAILABLE')); assert.equal(failure[0].type, 'error'); assert.equal(m.state(), 'idle');
  m.press(0); m.release(1000); assert.equal(m.transcript('   ')[0].error.code, 'NO_SPEECH');
  m.press(0); assert.equal(m.failed(new DictationError('MIC_BUSY'))[0].type, 'error'); assert.equal(m.state(), 'idle');
}
// Transcript insertion at the cursor or the end, with single spaces, never touching other text.
assert.deepEqual(insertTranscript('', 0, 0, 'hi'), { value: 'hi', caret: 2 });
assert.deepEqual(insertTranscript('Hello', 5, 5, 'world'), { value: 'Hello world', caret: 11 });
assert.deepEqual(insertTranscript('Hello end', 5, 5, 'big'), { value: 'Hello big end', caret: 9 });
assert.deepEqual(insertTranscript('a b', 1, 2, 'X'), { value: 'a X b', caret: 4 });
assert.equal(formatElapsed(65000), '1:05');

// Button roles: microphone when empty, send with text, stop while generating, none under a locked recording.
assert.equal(roleOf({ text: '' }), 'mic'); assert.equal(roleOf({ text: '  ' }), 'mic'); assert.equal(roleOf({ text: 'x' }), 'send');
assert.equal(roleOf({ text: '', generating: true }), 'stop'); assert.equal(roleOf({ text: 'x', generating: true }), 'stop');
assert.equal(roleOf({ text: '', dictation: 'holding' }), 'mic'); assert.equal(roleOf({ text: '', dictation: 'transcribing' }), 'mic'); assert.equal(roleOf({ text: '', dictation: 'locked' }), 'none');
assert.equal(roleOf({ text: '', hasMic: false }), 'send', 'a page without the microphone keeps Send');
// Regression (Android IME, first tap on Send did not send): a press on the round button engages dictation only with an empty draft.
assert.equal(micPressEngages(''), true); assert.equal(micPressEngages('  \n'), true); assert.equal(micPressEngages(undefined), true);
assert.equal(micPressEngages('ciao'), false, 'text present: the press belongs to Send, no dictation starts');
assert.equal(micPressEngages(' ciao '), false);
// The role is always derived from the live value: a composing draft (value set, no input event yet) is Send.
{
  const nodes = { '#prompt': { value: 'ciao' }, '#dictate': { hidden: false }, '#composer': { dataset: { dictation: 'idle' } }, '#stop-generation': { hidden: false }, '#composer [type=submit]': { hidden: true } };
  const fakeRoot = { querySelector: selector => nodes[selector] ?? null };
  const role = syncComposerAction(undefined, fakeRoot);
  assert.equal(role, 'send'); assert.equal(fakeRoot.querySelector('#dictate').hidden, true, 'the microphone leaves the slot as soon as text exists');
}

// Error mapping: stable codes, one hint each.
const INSTALL_HINT = 'Install a speech model in Models to dictate.';
const ENGINE_HINT = 'The speech engine could not start on this phone.';
for (const code of ['PERMISSION_DENIED', 'MIC_BUSY', 'NO_SPEECH', 'NOT_VISIBLE', 'NO_MODEL', 'QUEUE_REFUSED', 'TIMEOUT']) assert.equal(fromPhone({ code, message: 'native' }).message, DICTATION_MESSAGES[code], code);
assert.match(DICTATION_MESSAGES.MIC_MUTED, /silence.*privacy settings/); assert.equal(DICTATION_MESSAGES.NO_MODEL, INSTALL_HINT); assert.equal(DICTATION_MESSAGES.STT_UNAVAILABLE, ENGINE_HINT);
// MIC_MUTED keeps the phone's text ("opened but delivered no audio"); without text the web hint. Unknown codes keep the phone's text too.
const SILENT_MIC = 'The microphone opened but delivered no audio';
assert.equal(fromPhone({ code: 'MIC_MUTED', message: SILENT_MIC }).message, SILENT_MIC); assert.equal(fromPhone({ code: 'MIC_MUTED', message: SILENT_MIC }).code, 'MIC_MUTED');
assert.equal(fromPhone({ code: 'MIC_MUTED' }).message, DICTATION_MESSAGES.MIC_MUTED); assert.equal(fromPhone({ code: 'MIC_MUTED', message: ' ' }).message, DICTATION_MESSAGES.MIC_MUTED);
assert.equal(fromPhone({ code: 'SOME_NEW_CODE', message: SILENT_MIC }).message, SILENT_MIC, 'an unknown code shows the phone text');
assert.equal(fromPhone({ message: SILENT_MIC }).message, SILENT_MIC, 'no code: the phone text');
assert.equal(DICTATION_MESSAGES.QUEUE_REFUSED, 'The node is busy. Try again in a moment.');
assert.equal(DICTATION_MESSAGES.TRANSCRIPTION_FAILED, 'Transcription failed. Check the speech model and free RAM.');
assert.equal(fromPhone({ code: 'NO_MODEL' }).message, INSTALL_HINT, 'NO_MODEL: the install hint, whatever the text');
// STT_UNAVAILABLE is the engine's own failure: its text is shown as sent; no text shows the engine hint. A no-model state has its own code.
assert.equal(fromPhone({ code: 'STT_UNAVAILABLE', message: 'Speech-to-text is unavailable on this device' }).message, 'Speech-to-text is unavailable on this device');
assert.equal(fromPhone({ code: 'STT_UNAVAILABLE', message: '  ' }).message, ENGINE_HINT); assert.equal(fromPhone({ code: 'STT_UNAVAILABLE' }).message, ENGINE_HINT);
assert.equal(fromPhone({ code: 'STT_UNAVAILABLE', message: 'x' }).code, 'STT_UNAVAILABLE');
assert.equal(fromPhone({ code: 'STT_UNAVAILABLE', message: 'No speech-to-text model is installed' }).message, 'No speech-to-text model is installed', 'the code, not the wording, decides');
// TRANSCRIPTION_FAILED keeps the engine's message; without one, the hint. A model is active: the failure is never the install hint.
assert.equal(fromPhone({ code: 'TRANSCRIPTION_FAILED', message: 'whisper: out of memory' }).message, 'whisper: out of memory');
assert.equal(fromPhone({ code: 'TRANSCRIPTION_FAILED', message: '' }).message, DICTATION_MESSAGES.TRANSCRIPTION_FAILED);
assert.equal(fromPhone({ code: 'TRANSCRIPTION_FAILED' }).code, 'TRANSCRIPTION_FAILED');
assert.notEqual(fromPhone({ code: 'TRANSCRIPTION_FAILED', message: 'engine failed' }).message, INSTALL_HINT, 'model active + transcription failure is not the install hint');
assert.equal(fromPhone({ code: 'SOMETHING', message: 'native text' }).message, 'native text');
assert.equal(fromPhone({ code: 'SOMETHING' }).message, DICTATION_MESSAGES.FAILED, 'unknown code without text: the generic failure');
assert.notEqual(fromPhone({ code: 'SOMETHING', message: '' }).message, INSTALL_HINT, 'unknown codes never show the install hint');
// Availability text, stable code first. Code absent (older nodes and phones): the wording decides, as before.
assert.equal(speechUnavailableText({ text: 'No speech-to-text model is installed' }), INSTALL_HINT, 'no code: no-model wording');
assert.equal(speechUnavailableText({ text: undefined }), INSTALL_HINT, 'no code and no text: the install hint');
assert.equal(speechUnavailableText({ text: 'Speech-to-text is unavailable on this device' }), 'Speech-to-text is unavailable on this device', 'no code: the node text');
assert.equal(speechUnavailableText({ code: null, text: 'No speech model is installed' }), INSTALL_HINT, 'a null code is no code');
// code present: NO_MODEL is the install hint whatever the text says; ENGINE_UNAVAILABLE and unknown codes show their own text
assert.equal(speechUnavailableText({ code: 'NO_MODEL', text: 'Something else entirely' }), INSTALL_HINT, 'NO_MODEL: install hint, the text is not consulted');
assert.equal(speechUnavailableText({ code: 'NO_MODEL' }), INSTALL_HINT);
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE', text: 'whisper.cpp failed to load: no memory' }), 'whisper.cpp failed to load: no memory', 'engine text is shown');
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE', text: '' }), ENGINE_HINT, 'engine without text: the engine hint');
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE' }), ENGINE_HINT);
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE', text: 'No speech model is installed' }), 'No speech model is installed', 'a code present: the wording is not matched');
assert.equal(speechUnavailableText({ code: 'MIC_MUTED', text: SILENT_MIC }), SILENT_MIC, 'an unknown code shows the phone text');
assert.equal(speechUnavailableText({ code: 'SOMETHING_NEW' }), ENGINE_HINT, 'an unknown code without text: the engine hint');
// The node: its 503 text is kept unless it says no model; the codes of the node path are unchanged.
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE' }).code, 'STT_UNAVAILABLE'); assert.equal(fromNode(403, {}).code, 'FORBIDDEN'); assert.equal(fromNode(429, {}).code, 'QUEUE_FULL');
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE', message: 'Speech-to-text is unavailable on this device' }).message, 'Speech-to-text is unavailable on this device');
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE', message: 'No speech-to-text model is installed' }).message, INSTALL_HINT);
// The node with stable speech codes (LAN transport): NO_MODEL is the install hint, ENGINE_UNAVAILABLE its own text or the engine hint.
assert.equal(fromNode(503, { code: 'NO_MODEL', message: 'Pick a speech model' }).message, INSTALL_HINT, 'NO_MODEL on the node: install hint');
assert.equal(fromNode(503, { code: 'NO_MODEL', message: 'Pick a speech model' }).code, 'STT_UNAVAILABLE');
assert.equal(fromNode(503, { code: 'ENGINE_UNAVAILABLE', message: 'whisper failed to start' }).message, 'whisper failed to start');
assert.equal(fromNode(503, { code: 'ENGINE_UNAVAILABLE' }).message, ENGINE_HINT);
assert.equal(fromNode(503, { error: { code: 'ENGINE_UNAVAILABLE', message: 'library missing' } }).message, 'library missing', 'nested error body');
assert.equal(fromNode(400, { code: 'INVALID_AUDIO', message: 'bad' }).message, 'bad');
// The node's 503 carries `speechCode` next to the stable SPEECH_UNAVAILABLE code: it decides, STARTING is transient.
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE', speechCode: 'STARTING', message: 'The speech engine is starting' }).code, 'STARTING');
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE', speechCode: 'NO_MODEL', message: 'x' }).message, INSTALL_HINT);
assert.equal(fromNode(503, { code: 'SPEECH_UNAVAILABLE', speechCode: 'ENGINE_UNAVAILABLE', message: 'library missing' }).message, 'library missing');
assert.equal(fromNode(503, { code: 'STARTING' }).code, 'STARTING', 'a bare STARTING code');
// An engine failure on this audio is TRANSCRIPTION_FAILED with the node's message, not "speech unavailable".
assert.deepEqual([fromNode(503, { code: 'TRANSCRIPTION_FAILED', message: 'Transcription failed. Check free RAM.' })].map(e => [e.code, e.message]), [['TRANSCRIPTION_FAILED', 'Transcription failed. Check free RAM.']]);
assert.equal(fromNode(400, { code: 'INVALID_LANGUAGE', message: 'language must be "auto" or one of: de, en' }).message, 'language must be "auto" or one of: de, en');
// A capture failure keeps the phone's own text; without text the web hint.
assert.equal(fromPhone({ code: 'MIC_FAILED', message: 'The microphone opened but delivered no audio.' }).message, 'The microphone opened but delivered no audio.');
assert.equal(fromPhone({ code: 'MIC_FAILED' }).message, DICTATION_MESSAGES.MIC_FAILED);
assert.equal(fromPhone({ code: 'MIC_FAILED' }).code, 'MIC_FAILED');

// Controller with a fake transport and a fake clock: whole gesture flows, transcript only goes to view.insert.
function harness(overrides = {}) {
  const log = { inserts: [], errors: [], hints: [], announces: [], calls: [] }; let clock = 0, tickFn = null, failListener = null, levelListener = null, autoListener = null;
  const transport = {
    availability: () => overrides.availability ?? { ok: true, reason: '' },
    maxRecordingMs: () => overrides.phoneMaxMs ?? null,
    onAutoStop: listener => { autoListener = listener; return () => {}; },
    start: async options => { log.calls.push(['start', options.language]); if (overrides.startError) throw overrides.startError; if (overrides.startGate) await overrides.startGate.shift?.(); },
    stop: async () => { log.calls.push(['stop']); if (overrides.stopError) throw overrides.stopError; return overrides.text ?? 'dictated words'; },
    cancel: () => log.calls.push(['cancel']),
    onLevel: listener => { levelListener = listener; return () => {}; }, onFailure: listener => { failListener = listener; return () => {}; },
  };
  const view = { render: () => {}, level: level => log.levels = [...(log.levels ?? []), level], drag: () => {}, hint: text => log.hints.push(text), error: text => log.errors.push(text), announce: text => log.announces.push(text), insert: text => log.inserts.push(text) };
  const dictation = createDictation({ transport, view, language: () => overrides.language ?? 'it', blocked: () => overrides.blocked ?? '', now: () => clock, setTick: fn => { tickFn = fn; return 1; }, clearTick: () => { tickFn = null; } });
  return { dictation, log, advance: ms => { clock += ms; tickFn?.(); }, fail: error => failListener(error), level: value => levelListener(value), autoStop: () => autoListener?.() };
}
const settle = () => new Promise(resolve => setImmediate(resolve));
{
  const h = harness(); h.dictation.press(0, 0); await settle(); h.advance(1000); h.level(0.5); h.dictation.release(); await settle(); await settle();
  assert.deepEqual(h.log.calls, [['start', 'it'], ['stop']]); assert.deepEqual(h.log.inserts, ['dictated words']); assert.deepEqual(h.log.levels, [0.5]);
  assert.ok(h.log.announces.includes('Recording') && h.log.announces.includes('Transcribing'));
  assert.equal(h.dictation.state(), 'idle');
}
{ // short press: start then cancel, no stop, hint
  const h = harness(); h.dictation.press(0, 0); h.advance(100); h.dictation.release(); await settle();
  assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'cancel']); assert.deepEqual(h.log.hints, [SHORT_PRESS_HINT]); assert.deepEqual(h.log.inserts, []);
}
{ // slide to cancel: audio discarded, nothing inserted
  const h = harness(); h.dictation.press(300, 300); await settle(); h.advance(1000); h.dictation.move(300 - L.cancelDistance, 300); await settle();
  assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'cancel']); assert.deepEqual(h.log.inserts, []); assert.equal(h.dictation.state(), 'idle');
}
{ // a late cancel of a discarded recording never cancels the recording that began after it
  let openFirst; const gates = [new Promise(resolve => { openFirst = resolve; })];
  const h = harness({ startGate: gates });
  h.dictation.press(0, 0); h.advance(100); h.dictation.release(); // short press while the first start is still pending: cancel queued
  h.dictation.press(0, 0); // the next recording starts at once
  openFirst(); await settle(); await settle();
  assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'start'], 'the stale cancel is skipped: the second recording is not cancelled');
  assert.equal(h.dictation.state(), 'holding');
}
{ // lock, release, done
  const h = harness(); h.dictation.press(300, 300); await settle(); h.dictation.move(300, 300 - L.lockDistance); h.advance(2000); h.dictation.release(); assert.equal(h.dictation.state(), 'locked');
  h.dictation.done(); await settle(); await settle(); assert.deepEqual(h.log.inserts, ['dictated words']);
}
{ // cap: the clock stops the recording by itself
  const h = harness(); h.dictation.press(0, 0); await settle(); h.advance(L.maxRecordingMs); await settle(); await settle();
  assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'stop']); assert.deepEqual(h.log.inserts, ['dictated words']); assert.ok(h.log.announces.some(text => /Maximum recording/.test(text)));
}
{ // keyboard locked toggle
  const h = harness(); h.dictation.toggleLocked(); await settle(); h.advance(500); h.dictation.toggleLocked(); await settle(); await settle(); assert.deepEqual(h.log.inserts, ['dictated words']);
}
{ // unavailable and blocked: a clear reason, nothing starts
  const off = harness({ availability: { ok: false, reason: 'Dictation in the app is coming soon.' } }); assert.equal(off.dictation.press(0, 0), false); assert.deepEqual(off.log.errors, ['Dictation in the app is coming soon.']); assert.equal(off.log.calls.length, 0);
  const busy = harness({ blocked: 'Stop hands-free before you dictate: both use the microphone.' }); assert.equal(busy.dictation.press(0, 0), false); assert.match(busy.log.errors[0], /hands-free/);
}
{ // start failure and transcription failure show the hint, state returns to idle, no insert
  const denied = harness({ startError: new DictationError('PERMISSION_DENIED') }); denied.dictation.press(0, 0); await settle(); assert.deepEqual(denied.log.errors, [DICTATION_MESSAGES.PERMISSION_DENIED]); assert.equal(denied.dictation.state(), 'idle');
  const muted = harness({ stopError: new DictationError('MIC_MUTED') }); muted.dictation.press(0, 0); await settle(); muted.advance(1000); muted.dictation.release(); await settle(); await settle();
  assert.deepEqual(muted.log.errors, [DICTATION_MESSAGES.MIC_MUTED]); assert.deepEqual(muted.log.inserts, []);
  const lost = harness(); lost.dictation.press(0, 0); await settle(); lost.fail(new DictationError('MIC_BUSY')); assert.deepEqual(lost.log.errors, [DICTATION_MESSAGES.MIC_BUSY]); assert.equal(lost.dictation.state(), 'idle');
}

{ // the phone's advertised limit lowers the page cap (the controller reads it at every tick)
  const h = harness({ phoneMaxMs: 30000 }); h.dictation.press(0, 0); await settle(); h.advance(29999); assert.deepEqual(h.log.calls.map(call => call[0]), ['start']);
  h.advance(1); await settle(); await settle(); assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'stop']); assert.deepEqual(h.log.inserts, ['dictated words']);
}
{ // the phone ended the recording at its own cap: the text goes into the box, the UI leaves the recording state, nothing is sent
  const h = harness({ text: 'phone text' }); h.dictation.press(0, 0); await settle(); h.autoStop(); await settle(); await settle();
  assert.deepEqual(h.log.calls.map(call => call[0]), ['start', 'stop']); assert.deepEqual(h.log.inserts, ['phone text']); assert.equal(h.dictation.state(), 'idle');
  assert.ok(h.log.announces.some(text => /Maximum recording/.test(text))); assert.deepEqual(h.log.errors, []);
  h.autoStop(); await settle(); assert.deepEqual(h.log.inserts, ['phone text'], 'an auto-stop while idle does nothing');
}

// App transport: the native dictation messages over the voice port; unavailable until the phone advertises dictation.
{
  const sent = []; let deliver = () => {}; let present = true;
  const port = { available: () => present, send: message => { sent.push(message); return present; }, subscribe: listener => { deliver = listener; return () => {}; } };
  const transport = createAppTransport({ port });
  assert.deepEqual(transport.availability(), { ok: false, reason: APP_UNAVAILABLE_REASON }, 'no capability yet: unavailable');
  deliver({ type: 'dictation.capability', available: true }); assert.equal(transport.availability().ok, true);
  const levels = []; transport.onLevel(level => levels.push(level)); await transport.start({ language: 'it' });
  assert.deepEqual(sent.at(-1), { type: 'dictation.start', language: 'it' }); deliver({ type: 'dictation.level', dbfs: -30 }); assert.equal(levels.length, 1); assert.ok(levels[0] > 0 && levels[0] < 1);
  const pending = transport.stop(); assert.deepEqual(sent.at(-1), { type: 'dictation.stop' }); deliver({ type: 'dictation.transcript', text: 'ciao mondo' }); assert.equal(await pending, 'ciao mondo');
  await transport.start({}); assert.deepEqual(sent.at(-1), { type: 'dictation.start' }, 'automatic language: no field');
  await transport.start({ language: '', session: 'abc-1' }); assert.deepEqual(sent.at(-1), { type: 'dictation.start', session: 'abc-1' }, 'the dictation conversation id is sent, so the node keeps one detected language');
  const failing = transport.stop(); deliver({ type: 'dictation.error', code: 'STT_UNAVAILABLE', message: 'Speech-to-text is unavailable on this device' }); await assert.rejects(failing, error => error.code === 'STT_UNAVAILABLE' && error.message === 'Speech-to-text is unavailable on this device');
  // a transcription failure with the model active: the engine's message reaches the user, never the install hint
  const engineFailing = transport.stop(); deliver({ type: 'dictation.error', code: 'TRANSCRIPTION_FAILED', message: 'whisper: out of memory' }); await assert.rejects(engineFailing, error => error.code === 'TRANSCRIPTION_FAILED' && error.message === 'whisper: out of memory');
  await transport.start({}); const queued = transport.stop(); deliver({ type: 'dictation.error', code: 'QUEUE_REFUSED', message: 'x' }); await assert.rejects(queued, error => error.message === DICTATION_MESSAGES.QUEUE_REFUSED);
  const failures = []; transport.onFailure(error => failures.push(error.code)); await transport.start({}); deliver({ type: 'dictation.error', code: 'MIC_BUSY', message: 'x' }); assert.deepEqual(failures, ['MIC_BUSY']);
  await transport.start({}); transport.cancel(); assert.deepEqual(sent.at(-1), { type: 'dictation.cancel' });
  // early outcomes: a transcript or error sent with nobody waiting is held for the next stop(); nothing new is sent to the phone
  const before = sent.length;
  deliver({ type: 'dictation.transcript', text: 'early words' }); assert.equal(sent.length, before, 'a held transcript sends nothing');
  assert.equal(await transport.stop(), 'early words', 'a transcript that arrived before stop() resolves it');
  assert.equal(sent.length, before, 'stop() with a held outcome does not ask the phone again');
  deliver({ type: 'dictation.error', code: 'MIC_BUSY', message: 'x' }); await assert.rejects(transport.stop(), error => error.code === 'MIC_BUSY' && error.message === DICTATION_MESSAGES.MIC_BUSY, 'an idle early error is held for stop()');
  await transport.start({}); deliver({ type: 'dictation.transcript', text: 'stale' }); await transport.start({}); // a new recording drops the earlier held outcome
  const fresh = transport.stop(); deliver({ type: 'dictation.transcript', text: 'fresh' }); assert.equal(await fresh, 'fresh', 'start() clears held outcomes');
  // a transcript with no waiter while recording: the phone ended the recording; listeners learn it and stop() resolves at once
  let autoStops = 0; const unsubscribe = transport.onAutoStop(() => autoStops++);
  await transport.start({}); deliver({ type: 'dictation.transcript', text: 'auto words' }); assert.equal(autoStops, 1, 'auto-stop notified once');
  assert.equal(await transport.stop(), 'auto words'); unsubscribe();
  await transport.start({}); deliver({ type: 'dictation.error', code: 'PERMISSION_DENIED', message: 'x' }); await transport.stop().catch(() => {});
  // error with no waiter while recording: reported as a failure (the page leaves recording), not held
  const recordingFailures = []; transport.onFailure(error => recordingFailures.push(error.code)); await transport.start({});
  deliver({ type: 'dictation.error', code: 'MIC_BUSY', message: 'x' }); assert.deepEqual(recordingFailures, ['MIC_BUSY']);
  // the phone's advertised limit: only a positive number is used
  deliver({ type: 'dictation.capability', available: true, maxMs: 30000 }); assert.equal(transport.maxRecordingMs(), 30000);
  deliver({ type: 'dictation.capability', available: true }); assert.equal(transport.maxRecordingMs(), null, 'no limit field: none');
  deliver({ type: 'dictation.capability', available: true, maxMs: -5 }); assert.equal(transport.maxRecordingMs(), null);
  deliver({ type: 'dictation.capability', available: false }); assert.equal(transport.availability().ok, false);
  present = false; deliver({ type: 'dictation.capability', available: true }); assert.equal(transport.availability().ok, false, 'no port: unavailable');
  // timeout: a phone that never answers does not leave the button busy
  present = true; let fire = null; const slow = createAppTransport({ port, setTimer: fn => { fire = fn; return 1; }, clearTimer: () => {}, waitMs: 5 });
  const waiting = slow.stop(); fire(); await assert.rejects(waiting, error => error.code === 'TIMEOUT');
}

// App transport: the phone's capability reason replaces "coming soon"; no reason keeps it.
{
  const port = { available: () => true, send: () => true, subscribe: listener => { port.deliver = listener; return () => {}; } };
  const transport = createAppTransport({ port });
  // new phones: reason is the code string, code is NO_MODEL or ENGINE_UNAVAILABLE (absent when available), detail is the text
  port.deliver({ type: 'dictation.capability', available: false, reason: 'ENGINE_UNAVAILABLE', code: 'ENGINE_UNAVAILABLE', detail: 'Speech-to-text is unavailable on this device' });
  assert.deepEqual(transport.availability(), { ok: false, reason: 'Speech-to-text is unavailable on this device' }, 'engine code: the phone text is shown');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'NO_MODEL', code: 'NO_MODEL', detail: 'Pick a speech model in Models' });
  assert.deepEqual(transport.availability(), { ok: false, reason: INSTALL_HINT }, 'NO_MODEL code: the install hint, whatever the detail');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'ENGINE_UNAVAILABLE', code: 'ENGINE_UNAVAILABLE' });
  assert.deepEqual(transport.availability(), { ok: false, reason: ENGINE_HINT }, 'engine code without detail: the engine hint, not coming soon');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'NEW_CODE', code: 'NEW_CODE', detail: 'The microphone opened but delivered no audio' });
  assert.deepEqual(transport.availability(), { ok: false, reason: 'The microphone opened but delivered no audio' }, 'unknown code: the phone text');
  // older phones: no code, the detail wording decides (the reason field was the code then)
  port.deliver({ type: 'dictation.capability', available: false, reason: 'STT_UNAVAILABLE', detail: 'Speech-to-text is unavailable on this device' });
  assert.deepEqual(transport.availability(), { ok: false, reason: 'Speech-to-text is unavailable on this device' }, 'no code: the detail text');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'NO_MODEL', detail: 'No speech-to-text model is installed' });
  assert.deepEqual(transport.availability(), { ok: false, reason: INSTALL_HINT }, 'no code, no-model wording: the install hint');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'STT_UNAVAILABLE', detail: 'No speech-to-text model is installed' });
  assert.equal(transport.availability().reason, INSTALL_HINT, 'no code, a no-model text: the install hint');
  port.deliver({ type: 'dictation.capability', available: false });
  assert.deepEqual(transport.availability(), { ok: false, reason: APP_UNAVAILABLE_REASON }, 'no reason: coming soon');
  port.deliver({ type: 'dictation.capability', available: true });
  assert.deepEqual(transport.availability(), { ok: true, reason: '' });
  // the same code rules on a recording error: the phone's microphone message is shown under MIC_MUTED and unknown codes
  const micSent = []; const micPort = { available: () => true, send: m => { micSent.push(m); return true; }, subscribe: l => { micPort.deliver = l; return () => {}; } };
  const micTransport = createAppTransport({ port: micPort }); micPort.deliver({ type: 'dictation.capability', available: true });
  await micTransport.start({}); const silent = micTransport.stop(); micPort.deliver({ type: 'dictation.error', code: 'MIC_MUTED', message: 'The microphone opened but delivered no audio' });
  await assert.rejects(silent, error => error.code === 'MIC_MUTED' && error.message === 'The microphone opened but delivered no audio', 'MIC_MUTED: the phone message');
  await micTransport.start({}); const unknown = micTransport.stop(); micPort.deliver({ type: 'dictation.error', code: 'NEW_CODE', message: 'The microphone opened but delivered no audio' });
  await assert.rejects(unknown, error => error.message === 'The microphone opened but delivered no audio', 'unknown code: the phone message');
  await micTransport.start({}); const bare = micTransport.stop(); micPort.deliver({ type: 'dictation.error', message: 'The microphone opened but delivered no audio' });
  await assert.rejects(bare, error => error.message === 'The microphone opened but delivered no audio', 'no code: the phone message');
}

// Browser transport: capture in the page, one WAV, one POST; silence and empty recordings are explained before any request.
{
  const posts = []; let stopped = 0, onSamples = null;
  const make = (extra = {}) => createBrowserTransport({ startCapture: async options => { onSamples = options.onSamples; return { stop: () => { stopped++; } }; }, post: async (file, language) => { posts.push({ file, language }); return 'from node'; }, secure: () => true, supported: () => true, ...extra });
  const loud = Float32Array.from({ length: 16000 }, (_, index) => 0.3 * Math.sin(index / 10));
  const transport = make(); const levels = []; transport.onLevel(level => levels.push(level));
  await transport.start({ language: 'it' }); onSamples(loud); assert.equal(levels.length, 1);
  assert.equal(await transport.stop(), 'from node'); assert.equal(posts.length, 1); assert.equal(posts[0].language, 'it'); assert.equal(posts[0].file.type, 'audio/wav'); assert.equal(posts[0].file.size, 44 + 32000); assert.equal(stopped, 1);
  await transport.start({}); onSamples(new Float32Array(16000)); await assert.rejects(transport.stop(), error => error.code === 'MIC_MUTED'); assert.equal(posts.length, 1, 'silence is never uploaded');
  await transport.start({}); onSamples(loud.slice(0, 100)); await assert.rejects(transport.stop(), error => error.code === 'NO_SPEECH');
  await transport.start({}); onSamples(loud); transport.cancel(); assert.equal(posts.length, 1, 'cancel uploads nothing');
  assert.equal(make({ secure: () => false }).availability().ok, false); assert.match(make({ secure: () => false }).availability().reason, /secure connection/);
  assert.equal(make({ supported: () => false }).availability().ok, false); assert.equal(make({ serviceReason: () => 'off' }).availability().reason, 'off');
  await assert.rejects(make({ startCapture: async () => { throw new Error('Microphone permission was denied.'); } }).start({}), /permission was denied/);
}
// Node call: OpenAI-compatible multipart POST, language only when chosen, node errors mapped.
{
  const calls = [];
  const client = (status, body) => async (path, options) => { calls.push({ path, options }); return { ok: status < 400, status, json: async () => body }; };
  const text = await nodeTranscribe(client(200, { text: ' hi ' }))(new Blob(['x']), 'it'); assert.equal(text, ' hi ');
  assert.equal(calls[0].path, '/v1/audio/transcriptions'); assert.equal(calls[0].options.method, 'POST'); assert.equal(calls[0].options.body.get('language'), 'it'); assert.equal(calls[0].options.body.get('response_format'), 'json'); assert.ok(calls[0].options.body.get('file'));
  await nodeTranscribe(client(200, { text: '' }))(new Blob(['x']), ''); assert.equal(calls[1].options.body.has('language'), false, 'automatic: the node applies the saved preference');
  assert.equal(calls[1].options.body.has('session'), false, 'no session id: nothing is sent');
  await nodeTranscribe(client(200, { text: '' }))(new Blob(['x']), '', 'abc-1'); assert.equal(calls[2].options.body.get('session'), 'abc-1', 'the LAN transcription carries the dictation conversation id');
  await assert.rejects(nodeTranscribe(client(503, { code: 'SPEECH_UNAVAILABLE' }))(new Blob(['x'])), error => error.code === 'STT_UNAVAILABLE');
  await assert.rejects(nodeTranscribe(async () => { throw new Error('offline'); })(new Blob(['x'])), /offline/);
  // A node that never answers: the call is aborted after the wait bound and ends with TIMEOUT instead of waiting for ever.
  const hung = (path, options) => new Promise((_, reject) => options.signal.addEventListener('abort', () => reject(new Error('aborted'))));
  await assert.rejects(nodeTranscribe(hung, { waitMs: 20 })(new Blob(['x'])), error => error.code === 'TIMEOUT');
  // The caller's own abort (the user abandoned the wait) rejects at once and clears the timer.
  const abandon = new AbortController(); const waiting = nodeTranscribe(hung, { waitMs: 60000 })(new Blob(['x']), '', '', abandon.signal);
  abandon.abort(); await assert.rejects(waiting, error => error.code === 'FAILED');
}
// Transcribing can be abandoned: the machine allows discard, and the browser transport aborts the posted request.
{
  const m = createDictationMachine(); m.press(0); m.release(1000);
  assert.equal(m.state(), 'transcribing'); assert.deepEqual(types(m.discard()), ['cancel', 'drag']); assert.equal(m.state(), 'idle');
  let signal = null, stopped = 0;
  const transport = createBrowserTransport({ startCapture: async options => { var emit = options.onSamples; emit(new Float32Array(16000).fill(0.5)); return { stop: () => { stopped++; } }; },
    post: (file, language, session, abortSignal) => { signal = abortSignal; return new Promise(() => {}); }, secure: () => true, supported: () => true });
  await transport.start({}); transport.stop(); await new Promise(resolve => setTimeout(resolve, 5));
  assert.ok(signal && !signal.aborted, 'the post carries an abort signal'); transport.cancel(); assert.equal(signal.aborted, true, 'cancel while transcribing aborts the request');
}

// Markup and wiring: one round action slot with three buttons, tools inside the island, accessible names, tokens only.
const views = readFileSync(new URL('../web/views.js', import.meta.url), 'utf8');
const css = readFileSync(new URL('../web/chat-shell.css', import.meta.url), 'utf8');
const chat = readFileSync(new URL('../web/chat.js', import.meta.url), 'utf8');
const attachments = await import('../web/chat-attachments.js');
for (const label of ['Record voice message', 'Send message', 'Stop response']) assert.equal(views.split(`aria-label="${label}"`).length, 2, `${label}: exactly one button`);
const island = views.slice(views.indexOf('class="composer-island"'), views.indexOf('class="primary send'));
for (const marker of ['id="composer-plus"', 'id="prompt"', 'attachments()']) assert.ok(island.includes(marker), `${marker} is inside the island`);
assert.ok(!island.includes('type="submit"'), 'the action buttons sit beside the island');
assert.match(views, /id="dictation-live"[^>]*aria-live="polite"/);
assert.match(attachments.markup(), /id="attach-file"[\s\S]*id="take-photo"/); assert.doesNotMatch(attachments.noteMarkup(), /<button/);
// The island keeps only the paperclip and the camera; the image row lives in the attach sheet, which is not an island button.
const attachSheet = attachments;
const sheetMarkup = attachSheet.sheetMarkup(), islandAttach = attachments.markup().replace(sheetMarkup, '');
assert.deepEqual([...islandAttach.matchAll(/<button [^>]*id="([^"]+)"/g)].map(match => match[1]), ['attach-file', 'take-photo'], 'island buttons: paperclip and camera only');
assert.match(sheetMarkup, /<dialog id="attach-sheet"[\s\S]*id="attach-sheet-document"[\s\S]*id="attach-image"[\s\S]*id="attach-sheet-close"[\s\S]*<\/dialog>/);
assert.match(islandAttach, /id="attach-file"[^>]*aria-label="Attach"[^>]*disabled/); assert.match(islandAttach, /id="take-photo"[^>]*hidden/);
assert.deepEqual(attachSheet.attachChoice([]), { mode: 'none' }); assert.deepEqual(attachSheet.attachChoice(['image']), { mode: 'direct', kind: 'image' });
assert.deepEqual(attachSheet.attachChoice(['document']), { mode: 'direct', kind: 'document' }); assert.deepEqual(attachSheet.attachChoice(['document', 'image']), { mode: 'sheet' });
assert.match(css, /dialog\.attach-sheet\{/); assert.match(css, /\.attach-sheet-row\[hidden\]\{display:none\}/);
assert.doesNotMatch(css + sheetMarkup, /#[0-9a-fA-F]{3,6}\b|rgb\(/, 'attach sheet uses design tokens only');
assert.match(chat, /bindDictation\(/); assert.match(chat, /syncComposerAction\(/);
assert.match(css, /prefers-reduced-motion:reduce\)\{\.dictation-dot\{animation:none\}/); assert.match(css, /var\(--rec\)/);
const dictationCss = css.slice(css.indexOf('/* Dictation:'));
assert.doesNotMatch(dictationCss, /#[0-9a-fA-F]{3,8}\b/, 'dictation styles use design tokens only');
assert.match(css, /\.composer-action\{[^}]*width:var\(--touch-min\);height:var\(--touch-min\)/);
// Island order: plus, text field, paperclip, camera (the round action buttons sit outside the island).
const islandAt = marker => island.indexOf(marker);
assert.ok(islandAt('id="composer-plus"') < islandAt('id="prompt"') && islandAt('id="prompt"') < islandAt('attachments()'), 'island order: plus, text, attachments');
assert.ok(islandAttach.indexOf('id="attach-file"') < islandAttach.indexOf('id="take-photo"'), 'island order: paperclip before camera');
// Island geometry at a 360 px viewport, computed from the CSS: icons keep 44 px hit areas, the text field keeps >= 140 px.
const { rootTokens } = await import('./theme_palette_lib.mjs');
const stylesCss = readFileSync(new URL('../web/styles.css', import.meta.url), 'utf8');
const mobileCss = css.slice(css.indexOf('@media(max-width:650px){.chat-main{'));
const rulesOf = (source, selector) => {
  const match = new RegExp(`(?:^|[{}\\s;])${selector.replace(/[.[\]]/g, '\\$&')}\\{([^}]*)\\}`).exec(source);
  assert.ok(match, `rule ${selector} exists`);
  return Object.fromEntries(match[1].split(';').filter(Boolean).map(declaration => [declaration.slice(0, declaration.indexOf(':')).trim(), declaration.slice(declaration.indexOf(':') + 1).trim()]));
};
const toPx = value => {
  const token = /^var\((--[\w-]+)\)$/.exec(value);
  const resolved = token ? rootTokens().get(token[1]) : value;
  if (resolved === '0') return 0;
  const match = /^(\d+(?:\.\d+)?)px$/.exec(resolved ?? '');
  assert.ok(match, `${value} resolves to px`);
  return Number(match[1]);
};
const sides = value => { const parts = value.split(/\s+/).map(toPx); return parts.length === 1 ? [parts[0], parts[0]] : parts.length === 4 ? [parts[3], parts[1]] : [parts[1], parts[1]]; };
const VIEWPORT = 360, MIN_TEXT_FIELD = 140;
const [mainLeft, mainRight] = sides(rulesOf(mobileCss, '.chat-main').padding);
const composerWidth = VIEWPORT - mainLeft - mainRight;
const action = toPx(rulesOf(css, '.composer-action').width), composerGap = toPx(rulesOf(css, '.composer').gap);
const islandRule = rulesOf(css, '.composer-island');
const border = toPx(islandRule.border.split(/\s+/)[0]), [islandLeft, islandRight] = sides(islandRule.padding), islandGap = toPx(islandRule.gap);
const islandInner = composerWidth - action - composerGap - 2 * border - islandLeft - islandRight;
const iconHit = [toPx(rulesOf(stylesCss, '.icon-button').width), toPx(rulesOf(css, '.composer-tool').width), toPx(rulesOf(css, '.composer-tool').width)];
const textField = islandInner - iconHit.reduce((sum, width) => sum + width, 0) - islandGap * iconHit.length;
for (const width of iconHit) assert.ok(width >= toPx('var(--touch-min)'), 'island icon hit area is at least --touch-min');
assert.ok(toPx(rulesOf(css, '.composer-tool').height) >= toPx('var(--touch-min)'), 'island icon hit height is at least --touch-min');
assert.match(css, /\.composer \.composer-plus\{font-size:var\(--size-icon-compact\)\}/, 'plus glyph is 20 px');
assert.match(css, /\.composer-tool\.attach-action \.composer-icon\{width:var\(--size-icon-compact\);height:var\(--size-icon-compact\)\}/, 'paperclip and camera glyphs are 20 px');
assert.ok(textField >= MIN_TEXT_FIELD, `text field at ${VIEWPORT} px is ${textField}px, needs >= ${MIN_TEXT_FIELD}px`);
console.log(`Composer island at ${VIEWPORT} px: text field ${textField}px, icon hit areas ${iconHit.join('/')}px`);
// Send activation wiring (first-tap regression): Send keeps focus on mousedown (never cancels the click), the mic checks the live text
// on press, and the round button repaints on IME composition end and change, not only on input.
const dictationUi = readFileSync(new URL('../web/dictation-ui.js', import.meta.url), 'utf8');
assert.match(dictationUi, /send\?\.addEventListener\('mousedown', keepFocusOnSend\)/, 'Send keeps focus on tap');
assert.match(dictationUi, /const keepFocusOnSend = event => event\.preventDefault\(\);/);
assert.doesNotMatch(dictationUi, /addEventListener\('click', [a-zA-Z]*[Ss]end/, 'no click handler on Send');
assert.match(dictationUi, /if \(!micPressEngages\(input\.value\)\) \{ syncAction\(\); return; \}/, 'press decided from the live value');
assert.match(dictationUi, /input\.addEventListener\('compositionend', repaint\)/);
assert.match(dictationUi, /input\.addEventListener\('change', repaint\)/);
assert.match(dictationUi, /send\?\.removeEventListener\('mousedown', keepFocusOnSend\)/, 'cleanup removes the Send listener');
assert.doesNotMatch(dictationUi, /replaceChildren|replaceWith|\.outerHTML\s*=|cloneNode/, 'the round button node is never replaced during a tap');
// Gesture trust: a scripted (untrusted) pointer or key event never starts a recording; a trusted one does (sign-in permitting).
assert.equal(isUserGesture({ isTrusted: true }), true); assert.equal(isUserGesture({ isTrusted: false }), false); assert.equal(isUserGesture({}), false); assert.equal(isUserGesture(undefined), false);
{
  const make = ({ connected = true } = {}) => {
    const handlers = {}, nodes = {};
    const node = id => { const element = { id, hidden: false, disabled: false, dataset: {}, title: '', attrs: {}, style: { setProperty() {} }, textContent: '', value: '', selectionStart: 0, selectionEnd: 0,
      setAttribute(name, value) { this.attrs[name] = value; }, addEventListener(type, listener) { (handlers[id + ':' + type] ??= []).push(listener); }, removeEventListener() {}, dispatchEvent() {}, focus() {} }; return element; };
    nodes['#dictate'] = node('mic'); nodes['#composer'] = node('composer'); nodes['#prompt'] = node('prompt'); nodes['#dictation-bar'] = node('bar');
    const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener() {}, removeEventListener() {} };
    const calls = []; const notes = []; const opened = []; let prevented = 0;
    const transport = { kind: 'fake', availability: () => ({ ok: true, reason: '' }), start: async options => { calls.push(['start', options.language]); }, stop: async () => 'x', cancel: () => calls.push(['cancel']), onLevel: () => () => {}, onFailure: () => () => {} };
    const dispose = bindDictation({ openLogin: () => opened.push(true), note: text => notes.push(text), root, transport, language: () => 'en', connected: () => connected });
    const fire = (type, event) => { for (const listener of handlers['mic:' + type] ?? []) listener({ preventDefault() { prevented++; }, ...event }); };
    return { calls, notes, opened, fire, dispose, prevented: () => prevented, mic: nodes['#dictate'] };
  };
  const press = { button: 0, isPrimary: true, clientX: 10, clientY: 10, pointerId: 1 };
  const key = { key: 'Enter', repeat: false };
  // untrusted: nothing happens, not even the default action
  const scripted = make(); scripted.fire('pointerdown', { ...press, isTrusted: false }); scripted.fire('keydown', { ...key, isTrusted: false }); scripted.fire('keydown', { key: ' ', repeat: false, isTrusted: false });
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(scripted.calls, [], 'untrusted pointer and keyboard never start'); assert.deepEqual(scripted.notes, []); assert.equal(scripted.prevented(), 0); assert.deepEqual(scripted.opened, []);
  // trusted: the press records (and the keyboard toggles a locked recording)
  const genuine = make(); genuine.fire('pointerdown', { ...press, isTrusted: true }); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(genuine.calls, [['start', 'en']], 'a trusted press starts'); assert.ok(genuine.prevented() > 0);
  genuine.dispose();
  const typed = make(); typed.fire('keydown', { ...key, isTrusted: true }); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(typed.calls, [['start', 'en']], 'a trusted Enter starts a locked recording'); typed.dispose();
  // trusted but signed out: sign-in is asked, nothing starts
  const signedOut = make({ connected: false }); signedOut.fire('pointerdown', { ...press, isTrusted: true }); await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(signedOut.calls, []); assert.deepEqual(signedOut.opened, [true]); signedOut.dispose();
}

// Speech reason in the button: the stable code decides (NO_MODEL), the node's own text is shown otherwise; wording only without a code.
assert.doesNotMatch(dictationUi, /DICTATION_MESSAGES\.STT_UNAVAILABLE/, 'the button does not show the install hint for every failure');
assert.match(dictationUi, /speechUnavailableText\(\{ code: speech\.code, text: speech\.reason \}\)/, 'LAN caps: the stable code first, its text second');
assert.doesNotMatch(dictationUi, /speechUnavailableHint/, 'the wording-only helper is gone');
// LAN caps as the node answers them: NO_MODEL and ENGINE_UNAVAILABLE by code; code null or absent (older node) by wording.
assert.equal(speechUnavailableText({ code: 'NO_MODEL', text: 'No speech model is selected on the node' }), INSTALL_HINT, 'caps NO_MODEL: install hint');
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE', text: 'The speech engine is missing on the node' }), 'The speech engine is missing on the node', 'caps ENGINE_UNAVAILABLE: node text');
assert.equal(speechUnavailableText({ code: null, text: 'Speech-to-text is unavailable on this device' }), 'Speech-to-text is unavailable on this device', 'caps code null: wording');
assert.equal(speechUnavailableText({ code: null, text: 'No speech-to-text model is installed' }), INSTALL_HINT, 'caps code null, no-model text: install hint');
assert.equal(speechUnavailableText({ code: 'ENGINE_UNAVAILABLE', text: '' }), ENGINE_HINT, 'caps ENGINE_UNAVAILABLE without text: the engine hint');
// Phone re-asked: on start and on 'nodellm:updated', and on each press while unavailable (a press that is available does not ask).
{
  const handlers = {}, nodes = {};
  const node = id => ({ id, hidden: false, disabled: false, dataset: {}, title: '', attrs: {}, style: { setProperty() {} }, textContent: '', value: '', selectionStart: 0, selectionEnd: 0,
    setAttribute(name, value) { this.attrs[name] = value; }, addEventListener(type, listener) { (handlers[id + ':' + type] ??= []).push(listener); }, removeEventListener() {}, dispatchEvent() {}, focus() {} });
  nodes['#dictate'] = node('mic'); nodes['#composer'] = node('composer'); nodes['#prompt'] = node('prompt'); nodes['#dictation-bar'] = node('bar');
  const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener() {}, removeEventListener() {} };
  let queries = 0, available = false, online = false;
  const transport = { kind: 'fake', availability: () => available ? { ok: true, reason: '' } : { ok: false, reason: 'coming soon' }, query: () => { queries++; },
    start: async () => {}, stop: async () => 'x', cancel: () => {}, onLevel: () => () => {}, onFailure: () => () => {} };
  const updates = []; const previous = globalThis.addEventListener;
  globalThis.addEventListener = (type, listener) => { if (type === 'nodellm:updated') updates.push(listener); };
  let dispose;
  try { dispose = bindDictation({ openLogin() {}, note() {}, root, transport, language: () => 'en', connected: () => online }); }
  finally { globalThis.addEventListener = previous; }
  assert.equal(queries, 1, 'asked once at start');
  online = true;
  for (const listener of updates) await listener();
  assert.equal(queries, 2, "'nodellm:updated' asks the phone again");
  const press = { button: 0, isPrimary: true, clientX: 1, clientY: 1, pointerId: 1, isTrusted: true, preventDefault() {} };
  for (const listener of handlers['mic:pointerdown'] ?? []) listener(press);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(queries, 3, 'a press while unavailable asks again');
  available = true;
  for (const listener of handlers['mic:pointerdown'] ?? []) listener(press);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(queries, 3, 'an available press does not ask');
  dispose();
}

// STARTING (the speech model is loading): a transient hint, never the install hint; the page asks again on its own, bounded.
const LOADING_HINT = 'The speech model is still loading. Try again in a moment.';
{
  assert.equal(DICTATION_MESSAGES.STARTING, LOADING_HINT, 'STARTING: the transient hint');
  assert.equal(speechUnavailableText({ code: 'STARTING', text: 'Speech model is loading…' }), LOADING_HINT, 'STARTING code: the hint, not the detail');
  assert.equal(speechUnavailableText({ code: 'STARTING', text: '' }), LOADING_HINT, 'STARTING without detail: the hint');
  assert.equal(fromPhone({ code: 'STARTING', message: 'Speech model is loading…' }).code, 'STARTING', 'phone STARTING error keeps its code');
  assert.equal(fromPhone({ code: 'STARTING' }).message, LOADING_HINT, 'phone STARTING error: the hint');
  assert.equal(fromNode(503, { code: 'STARTING', message: 'Speech model is loading…' }).code, 'STARTING', 'LAN 503 STARTING is transient, not STT_UNAVAILABLE');
  assert.equal(fromNode(503, { code: 'STARTING' }).message, LOADING_HINT, 'LAN 503 STARTING: the hint');
  // App transport: STARTING is reported by starting() until the phone is ready; a later NO_MODEL is not STARTING.
  const port = { available: () => true, send: () => true, subscribe: listener => { port.deliver = listener; return () => {}; } };
  const transport = createAppTransport({ port });
  port.deliver({ type: 'dictation.capability', available: false, reason: 'STARTING', code: 'STARTING', detail: 'Speech model is loading…' });
  assert.deepEqual(transport.availability(), { ok: false, reason: LOADING_HINT }, 'app capability STARTING: the hint');
  assert.equal(transport.starting(), true, 'app capability STARTING: starting()');
  port.deliver({ type: 'dictation.capability', available: false, reason: 'NO_MODEL', code: 'NO_MODEL' });
  assert.equal(transport.starting(), false, 'NO_MODEL is not STARTING');
  port.deliver({ type: 'dictation.capability', available: true });
  assert.equal(transport.starting(), false, 'ready: not STARTING');
}
// The button asks again every STARTING_RETRY_MS, at most STARTING_RETRY_LIMIT times in a row; a press restarts the wait; ready stops it.
{
  const handlers = {}; const nodes = {};
  const node = id => ({ id, hidden: false, disabled: false, dataset: {}, title: '', style: { setProperty() {} }, textContent: '', value: '', selectionStart: 0, selectionEnd: 0,
    setAttribute() {}, addEventListener(type, listener) { (handlers[id + ':' + type] ??= []).push(listener); }, removeEventListener() {}, dispatchEvent() {}, focus() {} });
  for (const [selector, id] of [['#dictate', 'mic'], ['#composer', 'composer'], ['#prompt', 'prompt'], ['#dictation-bar', 'bar']]) nodes[selector] = node(id);
  const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener() {}, removeEventListener() {} };
  let starting = true, queries = 0;
  const transport = { kind: 'fake', availability: () => starting ? { ok: false, reason: LOADING_HINT } : { ok: true, reason: '' }, starting: () => starting, query: () => { queries++; },
    start: async () => {}, stop: async () => 'x', cancel: () => {}, onLevel: () => () => {}, onFailure: () => () => {} };
  const timers = [];
  const flush = () => new Promise(resolve => setImmediate(resolve));
  const fireNext = () => { const timer = timers.shift(); assert.ok(timer, 'a retry is scheduled'); assert.equal(timer.ms, STARTING_RETRY_MS); timer.fn(); };
  const dispose = bindDictation({ openLogin() {}, note() {}, root, transport, language: () => 'en', connected: () => true,
    setTimer: (fn, ms) => { timers.push({ fn, ms }); return timers.length; }, clearTimer: () => {} });
  assert.equal(timers.length, 1, 'starting: the first retry is scheduled at once');
  assert.equal(nodes['#dictate'].dataset.speech, 'starting', 'starting is marked on the button');
  for (let tick = 1; tick <= STARTING_RETRY_LIMIT; tick++) {
    const before = queries; fireNext(); assert.equal(queries, before + 1, 'each retry asks the phone again');
    await flush();
  }
  assert.equal(timers.length, 0, 'bounded: no retry after the limit');
  // a press while loading asks now and restarts the bounded wait
  const press = { button: 0, isPrimary: true, clientX: 1, clientY: 1, pointerId: 1, isTrusted: true, preventDefault() {} };
  for (const listener of handlers['mic:pointerdown'] ?? []) listener(press);
  await flush();
  assert.equal(timers.length, 1, 'a press restarts the wait');
  // ready: the next retry finds the model and nothing else is scheduled
  starting = false; fireNext(); await flush();
  assert.equal(timers.length, 0, 'ready: no more retries');
  assert.equal(nodes['#dictate'].dataset.speech, '', 'ready: not marked as starting');
  dispose();
}

// Regression: "Nothing was heard" stayed above the composer for good (it also sat over the hands-free panel); it now clears after a few seconds and when hands-free starts.
{
  const shown = []; const handlers = {}; const nodes = {};
  const node = id => ({ id, hidden: false, disabled: false, dataset: {}, title: '', style: { setProperty() {} }, textContent: '', value: '', selectionStart: 0, selectionEnd: 0,
    setAttribute() {}, addEventListener() {}, removeEventListener() {}, dispatchEvent() {}, focus() {} });
  for (const [selector, id] of [['#dictate', 'mic'], ['#composer', 'composer'], ['#prompt', 'prompt'], ['#dictation-bar', 'bar']]) nodes[selector] = node(id);
  const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener: (type, listener) => { handlers[type] = listener; }, removeEventListener() {} };
  const transport = { kind: 'fake', availability: () => ({ ok: false, reason: 'No speech model' }), starting: () => false, query() {}, start: async () => {}, stop: async () => 'x', cancel() {}, onLevel: () => () => {}, onFailure: () => () => {} };
  const timers = [];
  const dispose = bindDictation({ openLogin() {}, note: text => shown.push(text), root, transport, language: () => 'en', connected: () => true,
    setTimer: () => 1, clearTimer() {}, setNoteTimer: (fn, ms) => { timers.push({ fn, ms }); return timers.length; }, clearNoteTimer: id => { if (id) timers[id - 1].fn = null; } });
  assert.ok(handlers['handsfree-change'], 'dictation listens to hands-free');
  handlers['handsfree-change']({ detail: { active: true } });
  assert.deepEqual(shown, [''], 'starting hands-free clears a notice');
  dispose();
}
// Warm-up hint: the browser transport asks the node to ready its speech engine when recording starts; it never blocks or fails the recording.
{
  let warms = 0;
  const transport = createBrowserTransport({ startCapture: async () => ({ stop() {} }), post: async () => '', warm: () => { warms++; }, secure: () => true, supported: () => true });
  await transport.start({}); assert.equal(warms, 1, 'recording start warms the node'); transport.cancel();
  const failing = createBrowserTransport({ startCapture: async () => ({ stop() {} }), post: async () => '', warm: () => { throw new Error('boom'); }, secure: () => true, supported: () => true });
  await failing.start({}); // a throwing warm-up is ignored
  const calls = []; let clock = 1000;
  const ask = nodeWarm(async (path, options) => { calls.push({ path, options }); return { ok: true }; }, { now: () => clock });
  assert.equal(await ask(), true); assert.equal(calls[0].path, '/v1/audio/transcriptions/warm'); assert.equal(calls[0].options.method, 'POST'); assert.equal(calls[0].options.body, undefined, 'an empty POST');
  assert.equal(await ask(), false); assert.equal(calls.length, 1, 'rate limited in the page');
  clock += WARM_MIN_GAP_MS; assert.equal(await ask(), true); assert.equal(calls.length, 2);
  assert.equal(await nodeWarm(async () => { throw new Error('offline'); })(), false, 'a failure is swallowed');
  assert.equal(await nodeWarm(async () => ({ ok: false, status: 503 }))(), false, 'a refusal is not an error');
  assert.equal(transport.kind, 'browser');
}
console.log('dictation checks passed');

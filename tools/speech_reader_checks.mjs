// Read-aloud controller: manual only (a normal chat never speaks by itself), cancel rules, missing-voice notice.
import assert from 'node:assert/strict';
import { createSpeechReader, skipsNonProse } from '../web/speech-reader.js';

function fakeDevice({ voiceLanguages = ['it', 'en'] } = {}) {
  const device = {
    spoken: [], cancels: 0, ends: [],
    isAvailable: () => true,
    async voices(lang) { return { available: !lang || voiceLanguages.includes(lang), voices: [] }; },
    async speak(sentence, lang, onEnd) { device.spoken.push({ sentence, lang }); device.ends.push(onEnd); return true; },
    cancel() { device.cancels++; },
  };
  return device;
}
const settle = () => new Promise(resolve => setTimeout(resolve, 0));

// Owner's rule: a normal chat never speaks by itself. The reader has no automatic path at all (no observe, no preference),
// so a streamed or finished answer is silent; only the manual "Read aloud" action speaks.
const quiet = fakeDevice();
const silent = createSpeechReader({ output: () => quiet });
for (const retired of ['observe', 'autoRead', 'setAutoRead']) assert.equal(retired in silent, false, `${retired} no longer exists`);
await silent.restore().catch(() => {});
await settle();
assert.equal(quiet.spoken.length, 0, 'nothing is spoken without an explicit Read aloud');

// Manual read aloud and cancel
const manual = fakeDevice();
const manualReader = createSpeechReader({ output: () => manual });
const result = await manualReader.readAloud('Prima frase. Seconda frase.\n```js\nx()\n```');
assert.equal(result.ok, true);
assert.deepEqual(manual.spoken.map(item => item.sentence), ['Prima frase. Seconda frase.'], 'short sentences are read together');
let notices = [];
const unsubscribe = manualReader.subscribe(state => notices.push(state));
manualReader.cancel();
assert.ok(manual.cancels >= 1, 'manual read stops queued speech first, then cancel stops it');
assert.equal(manualReader.notice(), '');
assert.equal(notices.at(-1).speaking, false);
unsubscribe();

// Missing voice is reported, nothing is spoken in another voice
const none = fakeDevice({ voiceLanguages: ['en'] });
const missing = await createSpeechReader({ output: () => none }).readAloud('Questo è un test per il lettore.');
assert.equal(missing.ok, false);
assert.match(missing.message, /No Italian voice is installed/);
assert.equal(none.spoken.length, 0);

// Sign-out or a new user stops what is queued
const reset = createSpeechReader({ output: () => manual });
await reset.readAloud('Una frase da leggere ad alta voce.');
const before = manual.cancels;
reset.reset();
assert.equal(manual.cancels, before + 1, 'reset cancels the queue');

console.log('Speech reader checks passed: no automatic reading, manual read aloud, cancel and reset, missing-voice notice');

// App page: the phone's reason (no voice model) is shown for a missing voice and for a refused text, never a platform-engine hint
{
  const NO_VOICE = 'No voice model is active. Install one in Models.';
  const missing = { ...fakeDevice(), kind: 'app', async voices() { return { available: false, voices: [], problem: NO_VOICE }; } };
  const first = createSpeechReader({ output: () => missing });
  assert.equal((await first.readAloud('Ciao a tutti.')).message, NO_VOICE);
  assert.equal(first.notice(), NO_VOICE);
  let problem = NO_VOICE;
  const refusing = { ...fakeDevice(), kind: 'app', async speak() { return false; }, takeProblem() { const taken = problem; problem = ''; return taken; } };
  const second = createSpeechReader({ output: () => refusing });
  assert.equal((await second.readAloud('Ciao a tutti.')).message, NO_VOICE);
}
console.log('Speech reader app-voice notices passed');

// Player state machine: preparing -> speaking -> idle, one reader at a time, keyed by message, plain-language errors.
{
  const states = reader => { const seen = []; reader.subscribe(state => seen.push(state.status)); return seen; };
  const gate = () => { let release; const promise = new Promise(resolve => { release = resolve; }); return { promise, release }; };

  // Start: "preparing" until the first sentence is accepted, then "speaking" until the last one ends.
  const slow = gate(), device = fakeDevice();
  device.speak = async (sentence, lang, onEnd) => { await slow.promise; device.spoken.push({ sentence, lang }); device.ends.push(onEnd); return true; };
  const reader = createSpeechReader({ output: () => device });
  const seen = states(reader), first = {}, second = {};
  const running = reader.readAloud('Prima frase del messaggio. Seconda frase del messaggio.', first);
  await settle();
  assert.equal(reader.state().status, 'preparing', 'a visible preparing state while the first sentence is synthesized');
  assert.equal(reader.isReading(first), true, 'the message being read is marked');
  slow.release(); await running;
  assert.equal(reader.state().status, 'speaking');
  for (const end of device.ends) end();
  assert.equal(reader.state().status, 'idle', 'idle after the last sentence ends');
  assert.equal(reader.isReading(first), false);
  assert.deepEqual(seen.filter((status, index) => status !== seen[index - 1]), ['idle', 'preparing', 'speaking', 'idle']);

  // Stop: cancels the device and clears the marker.
  const stopDevice = fakeDevice(), stopper = createSpeechReader({ output: () => stopDevice });
  await stopper.readAloud('Una frase da fermare con Stop.', first);
  assert.equal(stopper.state().status, 'speaking');
  stopper.cancel();
  assert.equal(stopper.state().status, 'idle'); assert.equal(stopper.isReading(first), false); assert.ok(stopDevice.cancels >= 1);
  // A late end of a stopped sentence changes nothing.
  stopDevice.ends.forEach(end => end()); assert.equal(stopper.state().status, 'idle');

  // Switch message: one reader at a time, the new message replaces the old one.
  const switchDevice = fakeDevice(), switcher = createSpeechReader({ output: () => switchDevice });
  await switcher.readAloud('Primo messaggio da leggere.', first);
  const cancelsBefore = switchDevice.cancels;
  await switcher.readAloud('Secondo messaggio da leggere.', second);
  assert.ok(switchDevice.cancels > cancelsBefore, 'the first reading is stopped');
  assert.equal(switcher.isReading(first), false); assert.equal(switcher.isReading(second), true);
  switchDevice.ends[0]?.(); // the first message's late end must not touch the second one
  assert.equal(switcher.state().status, 'speaking');

  // Stop during preparing: the sentence that was being prepared is never spoken.
  const gated = gate(), lateDevice = fakeDevice();
  lateDevice.voices = async () => { await gated.promise; return { available: true, voices: [] }; };
  const late = createSpeechReader({ output: () => lateDevice });
  const pendingRead = late.readAloud('Una frase che non deve partire.', first);
  await settle(); assert.equal(late.state().status, 'preparing');
  late.cancel(); gated.release(); await pendingRead;
  assert.equal(lateDevice.spoken.length, 0); assert.equal(late.state().status, 'idle');

  // Errors: plain language, shown by the state (error), cleared by dismiss, never silent.
  const none = fakeDevice({ voiceLanguages: ['en'] }), failing = createSpeechReader({ output: () => none });
  const failedRead = await failing.readAloud('Questo è un test per il lettore.', first);
  assert.equal(failedRead.ok, false);
  assert.equal(failing.state().status, 'error'); assert.match(failing.state().notice, /Install one in Models/);
  assert.equal(failing.isReading(first), false, 'a failed read marks nothing');
  failing.dismiss(); assert.equal(failing.state().status, 'idle'); assert.equal(failing.notice(), '');
  const refusing = { ...fakeDevice(), speak: async () => false, takeProblem: () => 'The voice service is busy. Try again in a moment.' };
  const refused = createSpeechReader({ output: () => refusing });
  assert.equal((await refused.readAloud('Una frase rifiutata dal servizio.', first)).message, 'The voice service is busy. Try again in a moment.');
  assert.equal(refused.state().status, 'error');
  const empty = createSpeechReader({ output: () => fakeDevice() });
  assert.match((await empty.readAloud('```js\nx()\n```', first)).message, /Code, formulas and tables are skipped/);
  // Code and tables are skipped silently while prose is read; the player says so.
  const prose = fakeDevice(), skipper = createSpeechReader({ output: () => prose });
  await skipper.readAloud('Ecco il risultato finale.\n```js\nx()\n```\n| a | b |\n|---|---|\n', first);
  assert.deepEqual(prose.spoken.map(item => item.sentence), ['Ecco il risultato finale.']);
  assert.equal(skipper.state().skipped, true);
  assert.equal(skipsNonProse('Solo prosa normale.'), false);
  assert.equal(skipsNonProse('Formula $$x^2$$ qui.'), true);
}
console.log('Speech reader player state machine passed');

// Player pill and auto-stop triggers: the DOM-free view contract (labels, Stop button, page hidden) and the other entry points.
{
  const make = () => {
    const label = { textContent: '' }, stop = { textContent: '', attrs: {}, setAttribute(name, value) { this.attrs[name] = value; }, onclick: null };
    return { hidden: true, dataset: {}, label, stop, querySelector: selector => selector === '[data-speech-label]' ? label : stop };
  };
  const listeners = {};
  globalThis.document = { visibilityState: 'visible', addEventListener: (name, fn) => { listeners[name] = fn; }, removeEventListener() {} };
  const device = fakeDevice(), reader = createSpeechReader({ output: () => device }), pill = make();
  reader.bindPlayer(pill);
  assert.equal(pill.hidden, true);
  await reader.readAloud('Una frase da leggere ad alta voce.', {});
  assert.equal(pill.hidden, false); assert.equal(pill.label.textContent, 'Reading aloud'); assert.equal(pill.stop.attrs['aria-label'], 'Stop reading aloud');
  pill.stop.onclick();
  assert.equal(pill.hidden, true, 'Stop hides the player and stops the voice');
  await reader.readAloud('Un altro messaggio da leggere.', {});
  globalThis.document.visibilityState = 'hidden'; listeners.visibilitychange();
  assert.equal(reader.state().status, 'idle', 'a hidden page stops reading');
  const none = createSpeechReader({ output: () => fakeDevice({ voiceLanguages: [] }) }), errorPill = make();
  none.bindPlayer(errorPill);
  await none.readAloud('Questo è un test per il lettore.', {});
  assert.equal(errorPill.hidden, false); assert.match(errorPill.label.textContent, /voice is installed/); assert.equal(errorPill.stop.textContent, 'Dismiss');
  errorPill.stop.onclick(); assert.equal(errorPill.hidden, true);
  delete globalThis.document;
}
console.log('Speech reader player view and page-hidden stop passed');

// Auto-stop wiring: every entry point that must end a reading calls speech.cancel (source contract, no DOM needed).
{
  const { readFileSync } = await import('node:fs');
  const source = name => readFileSync(new URL(`../web/${name}`, import.meta.url), 'utf8');
  assert.match(source('handsfree.js'), /async start\(\) \{\n\s+if \(transport\) return;\n\s+speech\.cancel\(\)/, 'hands-free start stops reading');
  assert.match(source('dictation-ui.js'), /onStart: \(\) => speech\.cancel\(\)/, 'dictation start stops reading');
  assert.match(source('dictation-controller.js'), /if \(machine\.state\(\) === 'idle'\) onStart\(\)/);
  assert.match(source('chat.js'), /speech\.cancel\(\); handsfree\.stop\(\); historyStore\.reset\(\)/, 'chat switch stops reading');
  assert.match(source('chat.js'), /speech\.cancel\(\); handsfree\.stop\(\);\n?\s*if\(!attachments\.ready\(\)\)/, 'sending stops reading');
  assert.match(source('message-actions.js'), /speech\.cancel\(\); \/\/ the answer being read/, 'edit, regenerate and delete stop reading');
  assert.match(source('message-actions.js'), /speech\.isReading\(message\)\?'Stop reading':'Read aloud'/, 'single entry that becomes Stop reading');
  assert.match(source('views.js'), /id="speech-player"[^>]*role="status" aria-live="polite"/, 'the player is a live region');
}
console.log('Speech reader auto-stop wiring passed');

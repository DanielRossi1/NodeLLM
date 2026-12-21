// Regression checks from the web review of the voice and dictation files: a Stop during the node-voice refresh, the app dictation transport
// detaching from the voice port, and Stop silencing a spoken wait notice.
import assert from 'node:assert/strict';
import { createSpeechReader } from '../web/speech-reader.js';
import { createAppTransport } from '../web/dictation-transport.js';
import { bindDictation } from '../web/dictation-ui.js';
import { createHandsfree } from '../web/handsfree.js';

const settle = () => new Promise(resolve => setTimeout(resolve, 0));

// 1. A Stop (or a newer Read aloud) while the node voice is being looked up ends the reading: no stale notice, no speech.
{
  const device = { spoken: 0, cancels: 0, isAvailable: () => false, async voices() { return { available: true, voices: [] }; },
    async speak() { device.spoken++; return true; }, cancel() { device.cancels++; } };
  const reader = createSpeechReader({ output: () => device });
  const pending = reader.readAloud('Questo è un testo da leggere ad alta voce.');
  reader.cancel(); // pressed while the capability lookup is still in flight
  const result = await pending;
  assert.deepEqual(result, { ok: false, message: '' }, 'the superseded reading ends silently');
  assert.equal(reader.notice(), '', 'a cancelled reading leaves no notice behind');
  assert.equal(device.spoken, 0);

  let available = false;
  const late = { spoken: [], isAvailable: () => available, async voices() { return { available: true, voices: [] }; },
    async speak(sentence) { late.spoken.push(sentence); return true; }, cancel() {} };
  const second = createSpeechReader({ output: () => late });
  const first = second.readAloud('Prima risposta lunga abbastanza da leggere.');
  const again = second.readAloud('Seconda risposta lunga abbastanza da leggere.');
  available = true;
  await Promise.all([first, again]);
  assert.ok(late.spoken.every(text => text.startsWith('Seconda')), `only the newest reading speaks: ${late.spoken}`);
}

// 2. The app transport detaches from the voice port when the page is left (it used to subscribe for ever, once per chat visit).
{
  const subscribers = new Set();
  const port = { available: () => true, send: () => true, subscribe: listener => { subscribers.add(listener); return () => subscribers.delete(listener); } };
  const transport = createAppTransport({ port });
  assert.equal(subscribers.size, 1);
  transport.dispose();
  assert.equal(subscribers.size, 0, 'dispose unsubscribes');
  transport.dispose();

  const nodes = {};
  const node = id => ({ id, hidden: false, dataset: {}, style: { setProperty() {} }, attrs: {}, setAttribute(name, value) { this.attrs[name] = value; }, addEventListener() {}, removeEventListener() {}, dispatchEvent() {}, focus() {}, textContent: '', value: '' });
  for (const [selector, id] of [['#dictate', 'mic'], ['#composer', 'composer'], ['#prompt', 'prompt'], ['#dictation-bar', 'bar']]) nodes[selector] = node(id);
  const root = { visibilityState: 'visible', querySelector: selector => nodes[selector] ?? null, addEventListener() {}, removeEventListener() {} };
  let disposed = 0;
  const fake = { kind: 'fake', availability: () => ({ ok: true, reason: '' }), start: async () => {}, stop: async () => '', cancel() {}, onLevel: () => () => {}, onFailure: () => () => {}, dispose: () => disposed++ };
  bindDictation({ openLogin() {}, note() {}, root, transport: fake, connected: () => false })();
  assert.equal(disposed, 1, 'leaving the page disposes the transport');
}

// 3. Stop silences a wait notice that is being spoken (the state machine tracks no ticket for it).
{
  let cancels = 0; const ends = [];
  const output = { kind: 'browser', speak: (sentence, lang, onEnd) => { if (onEnd) ends.push(onEnd); return Promise.resolve(true); }, cancel: () => { cancels++; } };
  const port = { available: () => false, send: () => true, subscribe: () => () => {} };
  const handsfree = createHandsfree({
    startCapture: async () => ({ stop() {}, echoCancellation: false }), createDetector: () => ({ push: () => [] }),
    makeTurns: () => ({ start: async () => {}, cancel() {} }), output: () => output, port, sink: { user() {}, answer() {} },
  });
  await handsfree.start();
  handsfree.observeRun({ state: 'WAITING_APPROVAL', activeTool: 'tool-1' });
  await settle();
  assert.equal(ends.length, 1, 'the approval sentence is being spoken');
  handsfree.stop();
  assert.equal(cancels, 1, 'Stop cancels the spoken notice');

  await handsfree.start();
  handsfree.observeRun({ state: 'WAITING_APPROVAL', activeTool: 'tool-2' });
  await settle();
  ends.at(-1)(); // the notice finished by itself
  const before = cancels;
  handsfree.stop();
  assert.equal(cancels, before, 'nothing is cancelled when no notice is speaking');
}

// 4. A failing detector (or app port) never leaves the transport set.
for (const available of [false, true]) {
  const port = { available: () => available, send: message => { if (message.type === 'handsfree.start') throw new Error('port down'); return true; }, subscribe: () => () => {} };
  const handsfree = createHandsfree({
    startCapture: async () => ({ stop() {}, echoCancellation: false }), createDetector: () => { throw new Error('detector failed'); },
    makeTurns: () => ({ start: async () => {}, cancel() {} }), output: () => ({ kind: available ? 'app' : 'browser', speak: () => Promise.resolve(true), cancel() {} }), port, sink: { user() {}, answer() {} },
  });
  await handsfree.start();
  assert.equal(handsfree.active(), false, `transport reset after a start failure (app=${available})`);
}

console.log('Voice review checks passed: reader supersede, transport detach, Stop silences notices');

// Node voice for LAN browsers: speak event -> POST /v1/audio/speech per sentence -> audio element, in order, stoppable;
// voice selection rules (app, node, browser, none); hands-free uses the node voice only when the turn says so.
import assert from 'node:assert/strict';
import { createNodeVoice, NO_VOICE_MESSAGE, LOOKAHEAD } from '../web/node-voice.js';
import { createHandsfree } from '../web/handsfree.js';
import { createVoiceSession } from '../web/voice-session.js';
import { SILENT_OUTPUT, currentOutput } from '../web/speech-output.js';
import { createSpeechReader } from '../web/speech-reader.js';

const tick = () => new Promise(resolve => setTimeout(resolve, 0));
const settle = async () => { for (let i = 0; i < 8; i++) await tick(); };

function fakes({ failOn = null, available = true } = {}) {
  const log = { requests: [], audios: [], revoked: [], aborted: 0 };
  const pending = [];
  const client = () => async (path, options) => {
    const body = JSON.parse(options.body);
    log.requests.push({ path, body, headers: options.headers });
    options.signal.addEventListener('abort', () => log.aborted++);
    const gate = {}; gate.promise = new Promise(resolve => { gate.resolve = resolve; }); pending.push(gate);
    await gate.promise;
    if (failOn && body.input === failOn) return { ok: false, status: 503, json: async () => ({ message: 'The queue is full. Try again later.' }) };
    return { ok: true, status: 200, blob: async () => ({ wav: body.input }) };
  };
  const createAudio = url => { const audio = { url, played: 0, paused: 0, play() { audio.played++; return Promise.resolve(); }, pause() { audio.paused++; } }; log.audios.push(audio); return audio; };
  const urls = { createObjectURL: blob => `blob:${blob.wav}`, revokeObjectURL: url => log.revoked.push(url) };
  const voice = createNodeVoice({ client, capabilities: async () => ({ textToSpeech: { available, languages: ['en', 'it'] } }), connected: () => true, inApp: () => false, createAudio, urls });
  return { voice, log, pending };
}

// 1. Sentence-chunked pipeline: first audio after the first sentence only, look-ahead is bounded, playback is in order.
{
  const { voice, log, pending } = fakes();
  assert.equal(voice.isAvailable(), false, 'unknown until the capabilities were read');
  assert.equal(await voice.refresh(), true);
  assert.equal(voice.isAvailable(), true);
  const ends = [];
  for (const [index, sentence] of ['One.', 'Two.', 'Three.', 'Four.'].entries())
    assert.equal(await voice.speak(sentence, 'en-US', () => ends.push(index), { voice: 'F1', speed: 1.1 }), true);
  assert.equal(log.requests.length, LOOKAHEAD, 'at most the look-ahead is requested at once (a client never floods the queue)');
  assert.deepEqual(log.requests[0], { path: '/v1/audio/speech', body: { input: 'One.', response_format: 'wav', normalize: true, language: 'en', voice: 'F1', speed: 1.1 }, headers: { 'Content-Type': 'application/json' } });
  assert.equal(log.audios.length, 0, 'nothing plays before audio arrived');
  pending[1].resolve(); await settle();
  assert.equal(log.audios.length, 0, 'sentence two ready first: still waits for sentence one (order)');
  pending[0].resolve(); await settle();
  assert.equal(log.audios.length, 1); assert.equal(log.audios[0].url, 'blob:One.'); assert.equal(log.audios[0].played, 1);
  assert.equal(log.requests.length, 3, 'the next sentence is requested while the first plays');
  log.audios[0].onended(); await settle();
  assert.deepEqual(ends, [0]); assert.equal(log.audios[1].url, 'blob:Two.'); assert.deepEqual(log.revoked, ['blob:One.']);
  pending[2].resolve(); await settle();
  log.audios[1].onended(); await settle();
  assert.equal(log.requests.length, 4, 'the last sentence is requested once a slot is free'); pending[3].resolve(); await settle();
  log.audios[2].onended(); await settle(); log.audios[3].onended(); await settle();
  assert.deepEqual(ends, [0, 1, 2, 3]); assert.equal(voice.takeProblem(), '');
  assert.deepEqual(log.audios.map(audio => audio.url), ['blob:One.', 'blob:Two.', 'blob:Three.', 'blob:Four.']);
}

// 2. Barge-in / cancel: requests aborted, audio paused, nothing later plays, onEnd never fires after cancel.
{
  const { voice, log, pending } = fakes();
  await voice.refresh();
  const ends = [];
  await voice.speak('One.', 'it', () => ends.push(1)); await voice.speak('Two.', 'it', () => ends.push(2));
  pending[0].resolve(); await settle();
  assert.equal(log.audios.length, 1);
  voice.cancel();
  assert.equal(log.audios[0].paused, 1, 'the audio stops at once'); assert.equal(log.aborted, 1, 'the request still in flight is aborted');
  assert.deepEqual(log.revoked, ['blob:One.']);
  pending[1].resolve(); await settle();
  assert.equal(log.audios.length, 1, 'a late reply of the cancelled turn never plays'); assert.deepEqual(ends, []);
  await voice.speak('Three.', 'it'); assert.equal(log.requests.length, 3, 'a new turn after the cancel works');
}

// 2b. A cancel while the capabilities are still being read drops the sentence waiting for them (it must not play after the cancel).
{
  const log = { requests: 0, audios: 0 }; let release;
  const voice = createNodeVoice({ client: () => async () => { log.requests++; return { ok: true, status: 200, blob: async () => ({ wav: 'x' }) }; },
    capabilities: () => new Promise(resolve => { release = () => resolve({ textToSpeech: { available: true, languages: ['en'] } }); }), connected: () => true, inApp: () => false,
    createAudio: url => { log.audios++; return { url, play: () => Promise.resolve(), pause() {} }; }, urls: { createObjectURL: () => 'blob:x', revokeObjectURL() {} } });
  const ends = []; const accepted = voice.speak('Stale.', 'en', () => ends.push('stale'));
  voice.cancel(); release();
  assert.equal(await accepted, false, 'the sentence of the cancelled turn is refused'); await settle();
  assert.equal(log.requests, 0); assert.equal(log.audios, 0); assert.deepEqual(ends, []);
}

// 2c. An audio element that never ends is released by the watchdog: the next sentence plays and the problem is reported.
{
  const timers = []; const log = { audios: [] };
  const voice = createNodeVoice({ client: () => async () => ({ ok: true, status: 200, blob: async () => ({ wav: 'w' }) }), capabilities: async () => ({ textToSpeech: { available: true, languages: ['en'] } }),
    connected: () => true, inApp: () => false, createAudio: url => { const audio = { url, duration: 2, play: () => Promise.resolve(), pause() {} }; log.audios.push(audio); return audio; },
    urls: { createObjectURL: () => 'blob:w', revokeObjectURL() {} }, setTimer: (fn, ms) => { const timer = { fn, ms, cleared: false }; timers.push(timer); return timer; }, clearTimer: timer => { if (timer) timer.cleared = true; } });
  await voice.refresh(); const ends = [];
  await voice.speak('One.', 'en', () => ends.push(1)); await voice.speak('Two.', 'en', () => ends.push(2)); await settle();
  assert.equal(log.audios.length, 1); log.audios[0].onloadedmetadata();
  const live = timers.filter(timer => !timer.cleared); assert.equal(live.length, 1); assert.equal(live[0].ms, 2000 + 5000, 'the guard follows the clip length');
  live[0].fn(); await settle();
  assert.deepEqual(ends, [1]); assert.equal(log.audios.length, 2, 'the stalled clip no longer blocks the queue'); assert.match(voice.takeProblem(), /stopped before it finished/);
}

// 3. A failed sentence reports why once and does not stop the next one; a refused sign-in or the app refuses.
{
  const { voice, log, pending } = fakes({ failOn: 'Bad.' });
  await voice.refresh();
  const ends = [];
  await voice.speak('Bad.', 'it', () => ends.push('bad')); await voice.speak('Good.', 'it', () => ends.push('good'));
  pending[0].resolve(); pending[1].resolve(); await settle();
  assert.deepEqual(ends, ['bad']); assert.equal(voice.takeProblem(), 'The queue is full. Try again later.'); assert.equal(voice.takeProblem(), '');
  assert.equal(log.audios[0].url, 'blob:Good.');
  const app = createNodeVoice({ connected: () => true, inApp: () => true, capabilities: async () => ({ textToSpeech: { available: true } }) });
  assert.equal(await app.refresh(), false, 'the app page never uses the node voice (no key, text-only bridge)');
  assert.equal(await app.speak('x', 'it'), false);
  const none = fakes({ available: false }); assert.equal(await none.voice.refresh(), false); assert.equal(none.voice.isAvailable(), false);
}

// 4. The speak event: audio, voice and speed pass through the machine only for the node voice.
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  const spoken = data => { machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} }); return machine.dispatch({ type: 'voice', ticket: 1, event: 'speak', data })[0]; };
  assert.deepEqual(spoken({ text: 'Hi.', language: 'en', audio: 'node', voice: 'F2', speed: 1.05 }), { type: 'speak', ticket: 1, text: 'Hi.', language: 'en', audio: 'node', voice: 'F2', speed: 1.05 });
  machine.dispatch({ type: 'speech-confirmed' });
  assert.equal(Object.hasOwn(spoken({ text: 'Hi.', language: 'en' }), 'audio'), false, 'no hint, no node audio');
}

// 5. Selection rules outside a browser/app page: no app port, not in the app -> browser fallback; the node voice wins when active.
{
  assert.equal(currentOutput().kind === 'browser' || currentOutput().kind === 'node', true);
  assert.equal(SILENT_OUTPUT.isAvailable(), false);
  assert.equal(await SILENT_OUTPUT.speak('x'), false);
  const reader = createSpeechReader({ output: () => SILENT_OUTPUT });
  const result = await reader.readAloud('Hello there.');
  assert.deepEqual(result, { ok: false, message: NO_VOICE_MESSAGE }, 'no voice anywhere: the install hint');
  assert.equal(NO_VOICE_MESSAGE, 'No voice model is active. Install one in Models.');
}

// 6. Read aloud with the node voice goes through the same reader: sentences in order, the node's problem is shown.
{
  const { voice, log, pending } = fakes({ failOn: 'Second sentence is long enough.' });
  await voice.refresh();
  const reader = createSpeechReader({ output: () => voice });
  const result = await reader.readAloud('First sentence is long enough. Second sentence is long enough.');
  assert.equal(result.ok, true);
  pending[0].resolve(); pending[1].resolve(); await settle();
  assert.equal(log.audios.length, 1); log.audios[0].onended(); await settle();
  assert.equal(reader.notice(), 'The queue is full. Try again later.');
  reader.cancel();
}

// 7. Hands-free: an event with audio node uses the node voice (with its voice/speed); without it the page's own output; barge-in stops the node voice.
{
  const make = ({ audio }) => {
    const log = { spoken: [], cancels: 0, selected: [], unavailable: false };
    const nodeOutput = { kind: 'node', isAvailable: () => true, speak: async (sentence, lang, onEnd, options) => { log.spoken.push({ sentence, lang, options }); log.end = onEnd; return true; }, cancel: () => { log.cancels++; }, takeProblem: () => '' };
    const ownOutput = { kind: 'browser', isAvailable: () => !log.unavailable, speak: async (sentence) => { log.spoken.push({ sentence, own: true }); return true; }, cancel: () => { log.cancels++; } };
    let capture;
    let deliver;
    const handsfree = createHandsfree({
      startCapture: async ({ onSamples }) => { capture = onSamples; return { stop() {}, echoCancellation: true }; },
      createDetector: () => ({ push: () => [{ type: 'speech-confirmed' }, { type: 'utterance', samples: new Float32Array(16000), durationMs: 1000 }] }),
      makeTurns: d => { deliver = d; return { start: async ({ ticket }) => { d(ticket, 'answer', { text: 'Hello there. Second one.', run: 'r' }); d(ticket, 'speak', { text: 'Hello there. Second one.', language: 'en', ...(audio ? { audio: 'node', voice: 'F3', speed: 1.2 } : {}) }); d(ticket, 'done', {}); } }; },
      output: ({ prefer } = {}) => { log.selected.push(prefer); return prefer === 'node' ? nodeOutput : ownOutput; },
      port: { available: () => false, send: () => true, subscribe: () => () => {} },
      sink: { user() {}, answer() {} },
    });
    return { handsfree, log, speech: () => capture(new Float32Array(1)), deliver: (...args) => deliver(...args) };
  };
  const node = make({ audio: true });
  await node.handsfree.start(); node.speech(); await settle();
  assert.deepEqual(node.log.spoken.map(item => item.sentence), ['Hello there. Second one.']);
  assert.deepEqual(node.log.spoken[0].options, { voice: 'F3', speed: 1.2 }); assert.ok(node.log.selected.includes('node'));
  assert.equal(node.handsfree.snapshot().state, 'speaking');
  node.speech(); await settle(); // the person speaks again: barge-in stops the node voice
  assert.ok(node.log.cancels >= 1, 'barge-in cancels the node voice');
  node.handsfree.stop();

  const own = make({ audio: false });
  await own.handsfree.start(); own.speech(); await settle();
  assert.ok(own.log.spoken.every(item => item.own), 'without audio: node the page speaks with its own voice');
  own.handsfree.stop();

  const silent = make({ audio: false }); silent.log.unavailable = true;
  await silent.handsfree.start(); silent.speech(); await settle();
  assert.equal(silent.log.spoken.length, 0);
  assert.equal(silent.handsfree.snapshot().notice, NO_VOICE_MESSAGE, 'no voice: the page says what to do');
  silent.handsfree.stop();
}
console.log('Node voice checks passed: speak -> fetch -> play, order and look-ahead, cancel, failures, app refusal, selection, hands-free routing');

// Hands-free state machine and controller with fake transports: order STT -> LLM -> speech, ticket staleness,
// barge-in, stop releases the microphone, app transport, capture failure, and the UI stop rules (Stop, Escape, hidden page).
import assert from 'node:assert/strict';
import { createVoiceSession } from '../web/voice-session.js';
import { createHandsfree } from '../web/handsfree.js';
import { bindHandsfreeUi } from '../web/handsfree-ui.js';
import { createVoiceActivityDetector } from '../web/voice-vad.js';

const RATE = 16000;
const tone = ms => Float32Array.from({ length: RATE * ms / 1000 }, (_, i) => 0.3 * Math.sin(2 * Math.PI * 220 * i / RATE));
const silence = ms => new Float32Array(RATE * ms / 1000);
const join = (...parts) => { const out = new Float32Array(parts.reduce((n, p) => n + p.length, 0)); let o = 0; for (const p of parts) { out.set(p, o); o += p.length; } return out; };
const types = effects => effects.map(effect => effect.type);
const wait = () => new Promise(resolve => setTimeout(resolve, 0));

// ---- Reducer: browser transport ----
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  assert.equal(machine.snapshot().state, 'listening');
  let effects = machine.dispatch({ type: 'utterance', ticket: 1, file: 'wav', language: 'auto', request: { tools: [] } });
  assert.deepEqual(types(effects), ['start-turn']);
  assert.equal(machine.snapshot().state, 'transcribing');
  effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'transcript', data: { text: 'ciao' } });
  assert.deepEqual(effects, [{ type: 'append-user', text: 'ciao' }], 'the transcript is appended before the answer exists');
  assert.equal(machine.snapshot().transcript, 'ciao');
  machine.dispatch({ type: 'voice', ticket: 1, event: 'answering', data: { run: 'r1' } });
  assert.equal(machine.snapshot().state, 'answering');
  effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'answer', data: { text: 'Ciao! Come stai?', run: 'r1' } });
  assert.deepEqual(effects, [{ type: 'append-answer', text: 'Ciao! Come stai?', run: 'r1' }]);
  effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'speak', data: { text: 'Ciao! Come stai?', language: 'it' } });
  assert.deepEqual(types(effects), ['speak'], 'speech follows the complete answer');
  assert.equal(machine.snapshot().state, 'speaking');
  machine.dispatch({ type: 'voice', ticket: 1, event: 'done', data: {} });
  assert.equal(machine.snapshot().state, 'speaking', 'done does not end a speech still running');
  machine.dispatch({ type: 'speech-end', ticket: 1 });
  assert.equal(machine.snapshot().state, 'listening');
}

// Stale tickets: events of a cancelled turn never append messages or change the state
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} });
  assert.deepEqual(machine.dispatch({ type: 'speech-confirmed' }), [], 'confirmed speech alone never cancels the turn in flight');
  const cancelled = machine.dispatch({ type: 'utterance', ticket: 2, file: 'b', language: 'auto', request: {} });
  assert.deepEqual(types(cancelled), ['cancel-turn', 'start-turn'], 'a complete utterance replaces the turn in flight');
  assert.deepEqual(machine.dispatch({ type: 'voice', ticket: 1, event: 'transcript', data: { text: 'old' } }), [], 'the cancelled turn is stale');
  assert.deepEqual(machine.dispatch({ type: 'voice', ticket: 1, event: 'answer', data: { text: 'old answer' } }), []);
  assert.equal(machine.snapshot().transcript, '');
}

// Barge-in: confirmed speech (not a bare speech-start) while speaking cancels the speech; while transcribing it changes nothing
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'answer', data: { text: 'x' } });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 1, event: 'speak', data: { text: 'x' } })), ['speak']);
  assert.deepEqual(machine.dispatch({ type: 'speech-start' }), [], 'a bare speech start (it may be a blip dropped afterwards) leaves the voice playing');
  assert.equal(machine.snapshot().state, 'speaking');
  const barge = machine.dispatch({ type: 'speech-confirmed' });
  assert.ok(types(barge).includes('cancel-speech'), 'speech stops at once');
  assert.equal(machine.snapshot().state, 'listening');
  assert.deepEqual(machine.dispatch({ type: 'speech-end', ticket: 1 }), [], 'the end of the cancelled speech is ignored');
  machine.dispatch({ type: 'utterance', ticket: 2, file: 'b', language: 'auto', request: {} });
  assert.deepEqual(machine.dispatch({ type: 'speech-confirmed' }), [], 'speech during transcription does not cancel the turn');
  assert.equal(machine.snapshot().state, 'transcribing');
}

// Failure and cancel stop the chain with a notice; later stages do not run
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} });
  const effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'failed', data: { stage: 'stt', code: 'STT_FAILED', message: 'No speech was found.' } });
  assert.deepEqual(effects, []);
  assert.match(machine.snapshot().notice, /stt failed: No speech was found/);
  assert.equal(machine.snapshot().state, 'listening');
}

// End releases everything: cancel turn, cancel speech, release microphone
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'answer', data: { text: 'x' } });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'speak', data: { text: 'x' } });
  assert.deepEqual(types(machine.dispatch({ type: 'end' })), ['cancel-turn', 'cancel-speech', 'release-mic'], 'stop cancels the turn and speech and releases the microphone');
}

// ---- Reducer: app transport ----
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'app' });
  assert.deepEqual(machine.dispatch({ type: 'voice', event: 'speak', data: { text: 'x' } }), [], 'the app speaks natively: no speak effect');
  assert.deepEqual(types(machine.dispatch({ type: 'voice', event: 'transcript', data: { text: 'ciao' } })), ['append-user']);
  machine.dispatch({ type: 'app-state', state: 'answering', level: 0.4 });
  assert.equal(machine.snapshot().state, 'answering');
  assert.equal(machine.snapshot().level, 0.4);
  machine.dispatch({ type: 'app-state', state: 'bogus' });
  assert.equal(machine.snapshot().state, 'listening', 'unknown states map to listening');
  assert.deepEqual(types(machine.dispatch({ type: 'end' })), ['stop-app']);
  assert.equal(machine.snapshot().active, false);
  machine.dispatch({ type: 'begin', mode: 'app' });
  machine.dispatch({ type: 'app-state', state: 'error', message: 'Microphone denied' });
  assert.equal(machine.snapshot().active, false, 'an app error ends the page session');
  assert.equal(machine.snapshot().notice, 'Microphone denied');
}

// ---- Controller with fake transports ----
function harness({ capture, echoCancellation = false, appAvailable = false, speakAccepted = true, turnScript } = {}) {
  const log = { starts: [], cancels: [], spoken: [], user: [], answers: [], attached: [], stops: 0, released: 0, appSent: [], speechCancels: 0 };
  let deliver = () => {};
  let captured = null;
  const detectorOf = () => createVoiceActivityDetector();
  const port = { handlers: new Set(), available: () => appAvailable, send: m => { log.appSent.push(m); return true; }, subscribe(h) { this.handlers.add(h); return () => this.handlers.delete(h); } };
  // Mirrors currentOutput(): the app's speech adapter when the app speech port is attached, else the browser's.
  const output = {
    kind: appAvailable ? 'app' : 'browser',
    speak: (sentence, lang, onEnd) => { log.spoken.push({ sentence, lang }); if (onEnd) output.ends.push(onEnd); return Promise.resolve(speakAccepted); },
    cancel: () => { log.speechCancels++; },
    ends: [],
  };
  const handsfree = createHandsfree({
    startCapture: capture ?? (async ({ onSamples }) => { captured = onSamples; return { stop: () => { log.released++; }, echoCancellation }; }),
    createDetector: detectorOf,
    makeTurns: d => { deliver = d; return {
      start: async ({ ticket, file, language, request }) => { log.starts.push({ ticket, file, language, request }); if (turnScript) await turnScript(ticket, d); },
      cancel: ticket => log.cancels.push(ticket),
    }; },
    output: () => output, port,
    sink: { user: text => log.user.push(text), answer: (text, run) => log.answers.push({ text, run }), attach: run => log.attached.push(run) },
    readQuestion: async () => ({ question: 'Quale ti serve?', choices: ['Uno', 'Due', 'Tre'] }),
    request: () => ({ tools: [], previousRun: 'run-0' }),
  });
  return { handsfree, log, port, output, feed: samples => captured(samples), deliver: (...args) => deliver(...args), observe: run => handsfree.observeRun(run) };
}

// Full browser flow through the segmenter: utterance, STT, LLM, speech after the answer, microphone released on stop
{
  const h = harness({ turnScript: async (ticket, deliver) => {
    deliver(ticket, 'start', { id: 'turn-a' });
    deliver(ticket, 'transcript', { text: 'Che ore sono?' });
    deliver(ticket, 'answering', { run: 'run-9' });
    deliver(ticket, 'answer', { text: 'Sono le dieci. Buona giornata.', run: 'run-9' });
    deliver(ticket, 'speak', { text: 'Sono le dieci. Buona giornata.', language: 'it' });
    deliver(ticket, 'done', {});
  } });
  await h.handsfree.start();
  assert.equal(h.handsfree.active(), true);
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 1, 'one utterance, one turn');
  assert.equal(h.log.starts[0].language, null, 'the language is optional: absent means auto');
  assert.equal(h.log.starts[0].request.previousRun, 'run-0');
  assert.equal(h.log.starts[0].file.type, 'audio/wav');
  assert.deepEqual(h.log.user, ['Che ore sono?'], 'the transcript is appended once');
  assert.deepEqual(h.log.answers, [{ text: 'Sono le dieci. Buona giornata.', run: 'run-9' }], 'the answer is appended once');
  assert.deepEqual(h.log.spoken.map(s => s.sentence), ['Sono le dieci. Buona giornata.'], 'speech follows the answer; very short sentences are read together');
  assert.ok(h.log.spoken.every(s => s.lang === 'it'));
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.output.ends.at(-1)();
  await wait();
  assert.equal(h.handsfree.snapshot().state, 'listening', 'listening resumes after speech');
  h.handsfree.stop();
  assert.equal(h.log.released, 1, 'the microphone is released');
  assert.equal(h.handsfree.active(), false);
  assert.equal(h.handsfree.snapshot().active, false);
}

// Barge-in through the controller (echo cancellation verified on the track): speech-start during speech cancels it; a late deliver of the stopped session is ignored
{
  const h = harness({ echoCancellation: true, turnScript: async (ticket, deliver) => {
    deliver(ticket, 'answer', { text: 'Risposta lunga.', run: 'r' });
    deliver(ticket, 'speak', { text: 'Risposta lunga.', language: 'it' });
    deliver(ticket, 'done', {});
  } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.feed(join(tone(300), silence(1000)));
  assert.equal(h.log.speechCancels, 0, 'a 300 ms blip never stops the voice');
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.feed(join(tone(600)));
  assert.ok(h.log.speechCancels >= 1, 'speech stops once 400 ms of talking are confirmed');
  assert.equal(h.handsfree.snapshot().state, 'listening');
  h.handsfree.stop();
  const before = h.log.answers.length;
  h.deliver(h.log.starts[0].ticket, 'answer', { text: 'late', run: 'x' });
  assert.equal(h.log.answers.length, before, 'events after a stop are dropped');
}

// Half-duplex (no verified echo cancellation): the page's own voice, loud on the microphone, neither barges in nor becomes an utterance,
// nor in the 300 ms after it really ended; afterwards the person is heard again.
{
  const h = harness({ turnScript: async (ticket, deliver) => {
    deliver(ticket, 'answer', { text: 'Risposta lunga.', run: 'r' });
    deliver(ticket, 'speak', { text: 'Risposta lunga.', language: 'it' });
    deliver(ticket, 'done', {});
  } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.feed(join(tone(3000)));
  assert.equal(h.log.speechCancels, 0, 'own voice does not barge in without echo cancellation');
  h.output.ends.at(-1)();
  await wait();
  assert.equal(h.handsfree.snapshot().state, 'listening');
  h.feed(join(tone(250), silence(1200)));
  await wait();
  assert.equal(h.log.starts.length, 1, 'the echo tail after the voice ended starts no turn');
  h.feed(join(silence(100), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 2, 'the person is heard again after the tail');
  h.handsfree.stop();
}

// A blip (under 400 ms voiced) starts no turn; while a turn is in flight an utterance under 600 ms voiced does not replace it.
{
  const h = harness();
  await h.handsfree.start();
  h.feed(join(silence(200), tone(300), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 0, 'a blip is dropped before the STT');
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 1);
  h.feed(join(silence(200), tone(500), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 1, 'a short utterance does not replace the turn in flight');
  assert.deepEqual(h.log.cancels, []);
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 2, 'a substantial utterance replaces it');
  assert.deepEqual(h.log.cancels, [1]);
  h.handsfree.stop();
}

// NO_SPEECH of a fragment shows no notice.
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'a', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'failed', data: { stage: 'stt', code: 'NO_SPEECH', message: 'No speech was recognised.' } });
  assert.equal(machine.snapshot().notice, '');
  assert.equal(machine.snapshot().state, 'listening');
}

// Turn cancel while transcribing (a new utterance starts): the old turn is cancelled, the new one starts
{
  const h = harness();
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.deepEqual(h.log.cancels, [1], 'speech during the first turn cancels it (barge-in), then the second utterance starts');
  assert.equal(h.log.starts.length, 2);
  h.handsfree.stop();
  assert.deepEqual(h.log.cancels, [1, 2], 'a running turn is cancelled on stop');
}

// Capture failure: a clear message, no active state, no microphone
{
  const h = harness({ capture: async () => { throw new Error('Microphone permission was denied. Allow the microphone for this site and try again.'); } });
  await h.handsfree.start();
  assert.equal(h.handsfree.active(), false);
  assert.match(h.handsfree.snapshot().notice, /permission was denied/);
}

// Stop while the microphone is still opening: the late stream is released at once
{
  let resolveCapture;
  const h = harness({ capture: () => new Promise(resolve => { resolveCapture = resolve; }) });
  const starting = h.handsfree.start();
  h.handsfree.stop();
  let released = 0;
  resolveCapture({ stop: () => { released++; } });
  await starting;
  assert.equal(released, 1, 'a microphone opened after stop is released');
  assert.equal(h.handsfree.active(), false);
}

// App transport: start message, state and voice events, stop message; the browser never speaks or captures
{
  const h = harness({ appAvailable: true });
  await h.handsfree.start();
  assert.deepEqual(h.log.appSent[0].type, 'handsfree.start');
  assert.equal(h.log.appSent[0].language, undefined, 'no language field unless one is set');
  for (const handler of h.port.handlers) {
    handler({ type: 'handsfree.state', state: 'transcribing' });
    handler({ type: 'voice.event', event: 'transcript', data: { text: 'ciao dalla app' } });
    handler({ type: 'voice.event', event: 'answer', data: { text: 'Ciao.', run: 'app-run' } });
    handler({ type: 'voice.event', event: 'speak', data: { text: 'Ciao.', language: 'it' } });
    handler({ type: 'handsfree.state', state: 'speaking' }); // the app reports its own state; the page does not infer it
  }
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  assert.deepEqual(h.log.user, ['ciao dalla app']);
  assert.deepEqual(h.log.answers, [{ text: 'Ciao.', run: 'app-run' }]);
  assert.deepEqual(h.log.spoken, [], 'the browser does not speak in the app');
  h.handsfree.stop();
  assert.deepEqual(h.log.appSent.at(-1), { type: 'handsfree.stop' });
  for (const handler of h.port.handlers) handler({ type: 'handsfree.state', state: 'listening' });
  assert.equal(h.handsfree.snapshot().active, false, 'no state update after stop revives the session');
}

// Split parts of one speech join into one turn; a silent microphone stops the session with the phone's message
{
  const h = harness({ turnScript: async () => {} });
  await h.handsfree.start();
  const syllables = Array.from({ length: 45000 / 400 }, () => tone(300));
  h.feed(join(silence(300), ...syllables.flatMap(part => [part, silence(100)]), silence(1500)));
  await wait();
  assert.equal(h.log.starts.length, 1, 'a 45 s speech with split parts is one turn');
  assert.ok(h.log.starts[0].file.size > 44 + 2 * 16000 * 40, 'the turn carries the whole speech');
  h.handsfree.stop();
  await h.handsfree.start();
  h.feed(new Float32Array(16000 * 3));
  assert.equal(h.handsfree.active(), false, 'digital silence stops hands-free');
  assert.match(h.handsfree.snapshot().notice, /only digital silence/);
}

// The answering event attaches the chat's own follower to the run; the answer does not duplicate it
{
  const h = harness({ turnScript: async (ticket, deliver) => {
    deliver(ticket, 'transcript', { text: 'Che ore sono?' });
    deliver(ticket, 'answering', { stage: 'llm', run: 'run-7' });
    deliver(ticket, 'answer', { text: 'Sono le dieci.', run: 'run-7' });
    deliver(ticket, 'done', {});
  } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.deepEqual(h.log.attached, ['run-7'], 'the run is attached to the chat follower');
  assert.equal(h.log.answers.length, 1, 'the answer event reaches the sink once');
  h.handsfree.stop();
}

// Approval on screen: status shows the wait, the sentence is spoken once, speech and utterances do not cancel or start a turn
{
  const h = harness({ turnScript: async (ticket, deliver) => {
    deliver(ticket, 'answering', { stage: 'llm', run: 'run-8' });
  } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 1);
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-1' });
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-1' });
  await wait();
  assert.equal(h.handsfree.snapshot().waiting, 'approval');
  assert.deepEqual(h.log.spoken.map(s => s.sentence), ['I need your approval on the screen.'], 'spoken once');
  h.feed(join(tone(400)));
  assert.equal(h.log.cancels.length, 0, 'speech does not cancel the run while it waits for approval');
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 1, 'an utterance does not start a second turn while the card is open');
  assert.match(h.handsfree.snapshot().notice, /Answer on the screen first/);
  h.observe({ state: 'RUNNING', activeTool: 'tool-1' });
  assert.equal(h.handsfree.snapshot().waiting, null, 'the wait ends when the run goes on');
  h.handsfree.stop();
}

// Question card: the question and its three options are read once; the answer is given on screen only
{
  const h = harness({ turnScript: async (ticket, deliver) => { deliver(ticket, 'answering', { run: 'run-9' }); } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  h.observe({ state: 'WAITING_USER', activeTool: 'q-1' });
  h.observe({ state: 'WAITING_USER', activeTool: 'q-1' });
  await wait();
  assert.equal(h.handsfree.snapshot().waiting, 'question');
  assert.deepEqual(h.log.spoken.map(s => s.sentence), ['Question: Quale ti serve?', 'Option 1: Uno. Option 2: Due. Option 3: Tre.'], 'read once with the three options');
  h.handsfree.stop();
}

// App transport: the notices are spoken through the app's speech adapter, once per run, and never change the state
{
  const h = harness({ appAvailable: true });
  await h.handsfree.start();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-app' });
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-app' });
  await wait();
  assert.equal(h.handsfree.snapshot().waiting, 'approval');
  assert.deepEqual(h.log.spoken.map(s => s.sentence), ['I need your approval on the screen.'], 'the approval sentence is spoken once through the app adapter');
  assert.deepEqual(h.log.appSent.map(m => m.type), ['handsfree.start', 'handsfree.wait'], 'the wait is announced to the app; the notice text is not');
  assert.deepEqual(h.log.appSent[1], { type: 'handsfree.wait', reason: 'approval' });
  assert.equal(h.handsfree.snapshot().state, 'waiting', 'the wait is the shown state; a notice does not change it');
  h.observe({ state: 'WAITING_USER', activeTool: 'q-app' });
  h.observe({ state: 'WAITING_USER', activeTool: 'q-app' });
  await wait();
  assert.equal(h.handsfree.snapshot().waiting, 'question');
  assert.deepEqual(h.log.spoken.slice(1).map(s => s.sentence), ['Question: Quale ti serve?', 'Option 1: Uno. Option 2: Due. Option 3: Tre.'], 'the question and its three options are read once');
  h.observe({ state: 'RUNNING', activeTool: 'q-app' });
  assert.equal(h.handsfree.snapshot().waiting, null);
  h.handsfree.stop();
}

// App transport without the app speech adapter: the notice is shown only, the browser never reads it on the phone
{
  const h = harness({ appAvailable: true });
  h.output.kind = 'browser';
  await h.handsfree.start();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-nospeech' });
  await wait();
  assert.equal(h.handsfree.snapshot().waiting, 'approval', 'the wait is still shown');
  assert.deepEqual(h.log.spoken, [], 'no browser speech in the app transport');
  h.handsfree.stop();
}

// Reducer: a wait notice is an effect in both transports; the app transport has no speech ticket to end
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'app' });
  assert.deepEqual(types(machine.dispatch({ type: 'waiting', kind: 'approval', id: 'a1', text: 'I need your approval on the screen.' })), ['app-wait', 'speak-notice']);
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: 'approval', id: 'a1', text: 'I need your approval on the screen.' }), [], 'once per run');
  assert.deepEqual(types(machine.dispatch({ type: 'speech-end', ticket: 7, failed: true })), [], 'a notice end is ignored by the app state');
  assert.equal(machine.snapshot().notice, '', 'a failed notice does not change the notice');
}

// Wait effects: the app is told once per wait (with its reason) and once when the wait ends; a reason change is sent again
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'app' });
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: 'approval', id: 'w1' }), [{ type: 'app-wait', reason: 'approval' }]);
  assert.equal(machine.snapshot().state, 'waiting');
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: 'approval', id: 'w1' }), [], 'once per wait');
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: 'question', id: 'w2' }), [{ type: 'app-wait', reason: 'question' }], 'a new reason is announced');
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: null }), [{ type: 'app-resume' }]);
  assert.equal(machine.snapshot().state, 'listening', 'resume shows the turn state again');
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: null }), [], 'resume once');
}

// Browser transport: a wait sends nothing to the app, shows waiting over the running turn, and the turn state returns on resume
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'wav', language: 'auto', request: {} });
  assert.equal(machine.snapshot().state, 'transcribing');
  assert.deepEqual(machine.dispatch({ type: 'waiting', kind: 'approval', id: 'b1' }), [], 'no app message in the browser');
  assert.equal(machine.snapshot().state, 'waiting');
  assert.deepEqual(machine.dispatch({ type: 'utterance', ticket: 2, file: 'wav', language: 'auto', request: {} }), [], 'an utterance during the wait starts no turn');
  assert.equal(machine.snapshot().notice, 'Answer on the screen first.');
  machine.dispatch({ type: 'waiting', kind: null });
  assert.equal(machine.snapshot().state, 'transcribing', 'the turn state is shown again');
}

// App state 'waiting' from the phone is a known state; an app session that ends clears the wait
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'app' });
  machine.dispatch({ type: 'waiting', kind: 'question', id: 'q1' });
  machine.dispatch({ type: 'app-state', state: 'waiting', message: undefined });
  assert.equal(machine.snapshot().state, 'waiting');
  machine.dispatch({ type: 'app-state', state: 'error', message: 'Microphone denied' });
  assert.equal(machine.snapshot().waiting, null, 'an ended app session has no wait');
  assert.equal(machine.snapshot().state, 'error');
}

// Controller, app transport: wait and resume are sent once each; a wait survives a stop and is told again to a new session
{
  const h = harness({ appAvailable: true });
  await h.handsfree.start();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-w' });
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-w' });
  await wait();
  h.observe({ state: 'RUNNING', activeTool: 'tool-w' });
  h.observe({ state: 'RUNNING', activeTool: 'tool-w' });
  assert.deepEqual(h.log.appSent.map(m => m.type), ['handsfree.start', 'handsfree.wait', 'handsfree.resume'], 'once each');
  h.observe({ state: 'WAITING_USER', activeTool: 'q-w' });
  h.handsfree.stop();
  assert.equal(h.log.appSent.at(-1).type, 'handsfree.stop', 'stop during a wait is sent as a plain stop');
  await h.handsfree.start();
  assert.equal(h.log.appSent.at(-2).type, 'handsfree.start');
  assert.deepEqual(h.log.appSent.at(-1), { type: 'handsfree.wait', reason: 'question' }, 'the new session learns the run still waits');
  assert.equal(h.handsfree.snapshot().waiting, 'question');
  h.handsfree.stop();
}

// Controller, app transport: a run that is not waiting when a session starts sends no wait
{
  const h = harness({ appAvailable: true });
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-z' });
  h.observe({ state: 'RUNNING', activeTool: 'tool-z' });
  await h.handsfree.start();
  assert.deepEqual(h.log.appSent.map(m => m.type), ['handsfree.start']);
  h.handsfree.stop();
}

// Controller, browser transport: a session started while the run waits is told at once, and the utterance is refused
{
  const h = harness();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-b' });
  await h.handsfree.start();
  assert.equal(h.handsfree.snapshot().waiting, 'approval');
  assert.equal(h.handsfree.snapshot().state, 'waiting');
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(h.log.starts.length, 0, 'no turn while the run waits, even after a restart');
  h.handsfree.stop();
}

// App transport: the phone's level report moves the indicator (0..1 over -60..0 dBFS) and the UI renders it; a bad level is ignored
{
  const h = harness({ appAvailable: true });
  const root = fakeRoot();
  bindHandsfreeUi({ controller: h.handsfree, start: async () => {}, root });
  await h.handsfree.start();
  for (const handler of h.port.handlers) handler({ type: 'handsfree.level', dbfs: -30 });
  assert.equal(h.handsfree.snapshot().level, 0.5, '-30 dBFS is half of the -60..0 span');
  assert.equal(root.elements['handsfree-level'].style.props['--level'], '0.5', 'the indicator renders the app level');
  for (const handler of h.port.handlers) handler({ type: 'handsfree.level', dbfs: 'loud' });
  assert.equal(h.handsfree.snapshot().level, 0.5, 'a level that is not a number is ignored');
  for (const handler of h.port.handlers) handler({ type: 'handsfree.level', dbfs: -200 });
  assert.equal(root.elements['handsfree-level'].style.props['--level'], '0', 'levels below -60 dBFS show as silence');
  h.handsfree.stop();
}

// Chat switch: forgetting the followed run ends its wait in the app (resume before stop); nothing pending means nothing sent;
// a new session does not learn the forgotten wait; the browser transport sends nothing to the app
{
  const h = harness({ appAvailable: true });
  await h.handsfree.start();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-s' });
  assert.equal(h.handsfree.snapshot().waiting, 'approval');
  h.handsfree.forgetRun();
  assert.deepEqual(h.log.appSent.map(m => m.type), ['handsfree.start', 'handsfree.wait', 'handsfree.resume'], 'the switch ends the wait in the app');
  assert.equal(h.handsfree.snapshot().waiting, null);
  assert.equal(h.handsfree.snapshot().state, 'listening', 'the turn state under the wait is shown again');
  h.handsfree.forgetRun();
  assert.equal(h.log.appSent.length, 3, 'no second resume when nothing waits');
  h.handsfree.stop();
  await h.handsfree.start();
  assert.equal(h.log.appSent.at(-1).type, 'handsfree.start', 'a new session does not learn the forgotten wait');
  h.handsfree.stop();
}
{
  const h = harness();
  h.observe({ state: 'WAITING_APPROVAL', activeTool: 'tool-sb' });
  await h.handsfree.start();
  h.handsfree.forgetRun();
  assert.deepEqual(h.log.appSent, [], 'the browser transport has no app messages');
  assert.equal(h.handsfree.snapshot().waiting, null);
  h.handsfree.stop();
}

// ---- UI: Stop, Escape, hidden page, toggle ----
function fakeRoot() {
  const elements = {};
  const make = id => ({ id, hidden: false, textContent: '', attributes: {}, listeners: {}, style: { props: {}, setProperty(k, v) { this.props[k] = v; } },
    setAttribute(k, v) { this.attributes[k] = v; }, addEventListener(t, f) { (this.listeners[t] ??= new Set()).add(f); }, removeEventListener(t, f) { this.listeners[t]?.delete(f); } });
  for (const id of ['handsfree-toggle', 'handsfree-panel', 'handsfree-stop', 'handsfree-state', 'handsfree-level', 'handsfree-transcript', 'handsfree-notice']) elements[id] = make(id);
  const listeners = {};
  return {
    visibilityState: 'visible', elements, listeners,
    getElementById: id => elements[id] ?? null,
    addEventListener(t, f) { (listeners[t] ??= new Set()).add(f); },
    removeEventListener(t, f) { listeners[t]?.delete(f); },
    fire(t, event = {}) { for (const f of listeners[t] ?? []) f(event); },
  };
}
{
  const h = harness({ turnScript: async () => {} });
  const root = fakeRoot();
  let starts = 0;
  const cleanup = bindHandsfreeUi({ controller: h.handsfree, start: async () => { starts++; await h.handsfree.start(); }, root });
  assert.equal(root.elements['handsfree-panel'].hidden, true, 'panel hidden while stopped');
  root.elements['handsfree-toggle'].listeners.click.values().next().value({ isTrusted: false });
  await wait();
  assert.equal(starts, 0, 'a script-dispatched click never starts the microphone');
  assert.equal(h.handsfree.active(), false);
  root.elements['handsfree-toggle'].listeners.click.values().next().value({ isTrusted: true });
  await wait();
  assert.equal(starts, 1);
  assert.equal(root.elements['handsfree-panel'].hidden, false, 'panel shown while active');
  assert.equal(root.elements['handsfree-toggle'].attributes['aria-pressed'], 'true');
  assert.equal(root.elements['handsfree-state'].textContent, 'Listening');
  root.fire('keydown', { key: 'a' });
  assert.equal(h.handsfree.active(), true, 'other keys do not stop');
  root.fire('keydown', { key: 'Escape' });
  assert.equal(h.handsfree.active(), false, 'Escape stops');
  await h.handsfree.start();
  root.elements['handsfree-stop'].listeners.click.values().next().value();
  assert.equal(h.handsfree.active(), false, 'the Stop control stops');
  await h.handsfree.start();
  root.visibilityState = 'hidden';
  root.fire('visibilitychange');
  assert.equal(h.handsfree.active(), false, 'a hidden page stops hands-free');
  assert.equal(root.elements['handsfree-notice'].textContent, 'Hands-free stopped because the page was hidden.');
  cleanup();
  assert.equal(root.elements['handsfree-panel'].hidden, true, 'the panel stays hidden after the stop');
  assert.equal(root.listeners.keydown.size, 0);
}

// No automatic start: returning to a visible page, a port reconnect or a state message from the app never starts capture; only a trusted click does
{
  const h = harness({ appAvailable: true });
  const root = fakeRoot();
  let starts = 0;
  bindHandsfreeUi({ controller: h.handsfree, start: async () => { starts++; await h.handsfree.start(); }, root });
  root.visibilityState = 'visible'; root.fire('visibilitychange');
  for (const handler of h.port.handlers) handler({ type: 'handsfree.state', state: 'listening' });
  root.elements['handsfree-toggle'].listeners.click.values().next().value({ isTrusted: false });
  await wait();
  assert.equal(starts, 0, 'no start without a user click');
  assert.equal(h.handsfree.active(), false);
  assert.deepEqual(h.log.appSent, [], 'nothing is sent to the app');
}

// ---- Speaking while the model writes (18 Dec 2026): sentence events are read as they arrive ----
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'wav', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'answering', data: { run: 'r1' } });
  let effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'sentence', data: { text: 'Prima frase della risposta.', language: 'it', audio: 'node', voice: 'F2', speed: 1.1 } });
  assert.deepEqual(effects, [{ type: 'speak-sentence', ticket: 1, text: 'Prima frase della risposta.', language: 'it', audio: 'node', voice: 'F2', speed: 1.1 }]);
  assert.equal(machine.snapshot().state, 'speaking', 'the first sentence starts the speech while the answer is still being written');
  effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'sentence', data: { text: 'Seconda frase.', language: 'it' } });
  assert.deepEqual(types(effects), ['speak-sentence']);
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 9, event: 'sentence', data: { text: 'Di un altro turno.' } })), [], 'a stale ticket is never read');
  machine.dispatch({ type: 'voice', ticket: 1, event: 'answer', data: { text: 'Prima frase della risposta. Seconda frase.', run: 'r1' } });
  effects = machine.dispatch({ type: 'voice', ticket: 1, event: 'speak', data: { text: 'Prima frase della risposta. Seconda frase.', language: 'it', streamed: true } });
  assert.deepEqual(effects, [{ type: 'speak-finish', ticket: 1 }], 'the final speak event only closes the stream: the text is not read twice');
  machine.dispatch({ type: 'voice', ticket: 1, event: 'done', data: {} });
  assert.equal(machine.snapshot().state, 'speaking', 'the turn is done but the voice still reads');
  machine.dispatch({ type: 'speech-end', ticket: 1 });
  assert.equal(machine.snapshot().state, 'listening');
  // Without streamed sentences the speak event reads the whole text, as before.
  machine.dispatch({ type: 'utterance', ticket: 2, file: 'wav', language: 'auto', request: {} });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 2, event: 'speak', data: { text: 'Tutto insieme.', language: 'it', streamed: false } })), ['speak']);
}
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'browser' });
  machine.dispatch({ type: 'utterance', ticket: 1, file: 'wav', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 1, event: 'sentence', data: { text: 'Una frase che viene letta.', language: 'it' } });
  // Barge-in: confirmed speech stops the voice and the model run being written.
  assert.deepEqual(types(machine.dispatch({ type: 'speech-confirmed' })), ['cancel-speech', 'cancel-turn']);
  assert.equal(machine.snapshot().state, 'listening');
  // A failure after sentences were read stops the voice.
  machine.dispatch({ type: 'utterance', ticket: 3, file: 'wav', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 3, event: 'sentence', data: { text: 'Un\'altra frase da leggere.', language: 'it' } });
  const failure = machine.dispatch({ type: 'voice', ticket: 3, event: 'failed', data: { stage: 'llm', message: 'cut' } });
  assert.ok(types(failure).includes('cancel-speech'));
  // A refused sentence silences the rest of the answer.
  machine.dispatch({ type: 'utterance', ticket: 4, file: 'wav', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 4, event: 'sentence', data: { text: 'Questa non viene accettata.', language: 'it' } });
  machine.dispatch({ type: 'speech-end', ticket: 4, failed: true, reason: 'No voice' });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 4, event: 'sentence', data: { text: 'Le frasi dopo restano mute.', language: 'it' } })), []);
  // ...and the final speak event of that turn never reads the whole answer again (a failed voice must not repeat the part that was read).
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 4, event: 'speak', data: { text: 'Questa non viene accettata. Le frasi dopo restano mute.', language: 'it', streamed: true } })), [], 'streamed: true is final');
  machine.dispatch({ type: 'voice', ticket: 4, event: 'done', data: {} });
  assert.equal(machine.snapshot().state, 'listening');
  // One stream per turn: after its stream ended (even without a failure) a later sentence of the same turn does not open a second one.
  machine.dispatch({ type: 'utterance', ticket: 5, file: 'wav', language: 'auto', request: {} });
  machine.dispatch({ type: 'voice', ticket: 5, event: 'sentence', data: { text: 'Prima frase letta davvero.', language: 'it' } });
  machine.dispatch({ type: 'speech-end', ticket: 5, failed: false });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 5, event: 'sentence', data: { text: 'Una frase che arriva dopo.', language: 'it' } })), [], 'no second stream in the same turn');
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 5, event: 'speak', data: { text: 'Prima frase letta davvero. Una frase che arriva dopo.', language: 'it', streamed: true } })), []);
  // The next turn streams normally.
  machine.dispatch({ type: 'voice', ticket: 5, event: 'done', data: {} });
  machine.dispatch({ type: 'utterance', ticket: 6, file: 'wav', language: 'auto', request: {} });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', ticket: 6, event: 'sentence', data: { text: 'Un nuovo turno parla.', language: 'it' } })), ['speak-sentence']);
}
{
  const machine = createVoiceSession();
  machine.dispatch({ type: 'begin', mode: 'app' });
  assert.deepEqual(types(machine.dispatch({ type: 'voice', event: 'sentence', data: { text: 'La app parla da sola.', language: 'it' } })), [], 'the app speaks natively: no page speech');
}
{ // controller: sentences go to the voice in order while the turn runs; the speech ends after the stream is finished and the last sentence played
  const h = harness({ turnScript: async (ticket, deliver) => {
    deliver(ticket, 'transcript', { text: 'Dimmi.' });
    deliver(ticket, 'answering', { run: 'run-s' });
    deliver(ticket, 'sentence', { text: 'Questa è la prima frase.', language: 'it', index: 0 });
    deliver(ticket, 'sentence', { text: 'Questa è la seconda frase.', language: 'it', index: 1 });
  } });
  await h.handsfree.start();
  h.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.deepEqual(h.log.spoken.map(s => s.sentence), ['Questa è la prima frase.', 'Questa è la seconda frase.']);
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.output.ends.forEach(end => end()); await wait();
  assert.equal(h.handsfree.snapshot().state, 'speaking', 'all played, but the stream is not finished yet: the model may still write');
  const ticket = h.log.starts[0].ticket;
  h.deliver(ticket, 'sentence', { text: 'Questa è la terza frase.', language: 'it', index: 2 });
  h.deliver(ticket, 'answer', { text: 'x', run: 'run-s' });
  h.deliver(ticket, 'speak', { text: 'x', language: 'it', streamed: true });
  h.deliver(ticket, 'done', {});
  await wait();
  assert.equal(h.log.spoken.length, 3);
  assert.equal(h.handsfree.snapshot().state, 'speaking');
  h.output.ends.slice(2).forEach(end => end()); await wait();
  assert.equal(h.handsfree.snapshot().state, 'listening', 'finished stream and last sentence played');
  h.handsfree.stop();
}

console.log('Voice session checks passed: browser order STT, LLM, speech; stale tickets; barge-in; failure and stop; microphone release; app transport; capture failure; waits and resume in both transports; Stop, Escape, hidden-page rules');

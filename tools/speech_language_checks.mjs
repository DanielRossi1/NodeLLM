// Speech language (Profile > Personalization, docs/speech.md "Language"): the code is read at each hands-free start and each
// utterance, sent to the app start message and to the turn request, and omitted for Automatic. Fake port and turns; no network.
import assert from 'node:assert/strict';
import { speechLanguage, SPEECH_LANGUAGES } from '../web/speech-language.js';
import { createHandsfree } from '../web/handsfree.js';
import { createVoiceActivityDetector } from '../web/voice-vad.js';
import { speechSession } from '../web/speech-session.js';

const RATE = 16_000;
const tone = ms => Float32Array.from({ length: RATE * ms / 1000 }, (_, i) => 0.3 * Math.sin(2 * Math.PI * 220 * i / RATE));
const silence = ms => new Float32Array(RATE * ms / 1000);
const join = (...parts) => { const out = new Float32Array(parts.reduce((n, p) => n + p.length, 0)); let o = 0; for (const p of parts) { out.set(p, o); o += p.length; } return out; };
const wait = () => new Promise(resolve => setTimeout(resolve, 0));

assert.deepEqual(SPEECH_LANGUAGES.map(([code]) => code), ['', 'it', 'en', 'fr', 'de', 'es', 'pt'], 'the closed list matches SpeechLanguage.codes');
assert.equal(speechLanguage.current(), '', 'Automatic until a preference is loaded');
await assert.rejects(() => speechLanguage.save('xx'), /Unknown speech language/, 'an unknown code is refused before any request');
assert.equal(await speechLanguage.load(), '', 'signed out: Automatic and no request');

/** appAvailable: the phone's port (the phone captures and sends the start message); otherwise the browser captures and runs turns. */
function controller(language, appAvailable) {
  const sent = [], starts = [];
  let captured = null;
  const port = { available: () => appAvailable, send: m => { sent.push(m); return true; }, subscribe: () => () => {} };
  const output = { kind: appAvailable ? 'app' : 'browser', speak: () => Promise.resolve(true), cancel() {} };
  const handsfree = createHandsfree({
    startCapture: async ({ onSamples }) => { captured = onSamples; return { stop() {} }; },
    createDetector: () => createVoiceActivityDetector(),
    makeTurns: () => ({ start: async turn => { starts.push(turn); }, cancel() {} }),
    output: () => output, port, sink: { user() {}, answer() {}, attach() {} },
    request: () => ({ tools: [] }), language,
  });
  return { handsfree, sent, starts, feed: samples => captured(samples) };
}

// Phone: the start message carries the preference, read again at each start.
{
  let language = 'fr';
  const h = controller(() => language || null, true);
  await h.handsfree.start();
  assert.equal(h.sent[0].type, 'handsfree.start');
  assert.equal(h.sent[0].language, 'fr', 'the app start message carries the preference');
  h.handsfree.stop('done');
  language = 'de';
  await h.handsfree.start();
  assert.equal(h.sent.at(-1).language, 'de', 'the next start uses the changed preference');
  h.handsfree.stop('done');
}

// Browser: every utterance turn carries the preference; Automatic sends null (the engine detects the language).
{
  const fr = controller(() => 'fr', false);
  await fr.handsfree.start();
  fr.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(fr.starts.length, 1, 'one utterance, one turn');
  assert.equal(fr.starts[0].language, 'fr', 'the turn request carries the preference');
  fr.handsfree.stop('done');

  const automatic = controller(() => null, false);
  await automatic.handsfree.start();
  automatic.feed(join(silence(200), tone(900), silence(1000)));
  await wait();
  assert.equal(automatic.starts[0].language, null, 'Automatic sends null on the turn');
  automatic.handsfree.stop('done');
  const appAutomatic = controller(() => null, true);
  await appAutomatic.handsfree.start();
  assert.equal('language' in appAutomatic.sent[0], false, 'Automatic sends no language key to the app');
  appAutomatic.handsfree.stop('done');
}

// Session: the browser turns of one hands-free run share an id; a new run (and a saved setting) gets a new one; ids fit the node's rule.
{
  const run = controller(() => null, false);
  await run.handsfree.start();
  run.feed(join(silence(200), tone(900), silence(1000))); await wait();
  run.feed(join(tone(900), silence(1000))); await wait();
  assert.equal(run.starts.length, 2);
  assert.match(run.starts[0].session, /^[A-Za-z0-9_.-]{1,64}$/, 'the turn carries a well-formed session id');
  assert.equal(run.starts[0].session, run.starts[1].session, 'one run, one session');
  run.handsfree.stop('done');
  await run.handsfree.start();
  run.feed(join(silence(200), tone(900), silence(1000))); await wait();
  assert.notEqual(run.starts[2].session, run.starts[0].session, 'a new run starts a new session');
  run.handsfree.stop('done');
  const before = speechSession.id(); assert.equal(speechSession.id(), before, 'the dictation session is stable'); assert.notEqual(speechSession.renew(), before, 'renew starts a new one');
}

// Warm-up: browser capture asks the node to ready its speech engine at the start of a listening run; the app transport does not (the phone warms itself).
{
  let warms = 0;
  const run = async appAvailable => {
    const port = { available: () => appAvailable, send: () => true, subscribe: () => () => {} };
    const output = { kind: appAvailable ? 'app' : 'browser', speak: () => Promise.resolve(true), cancel() {} };
    const h = createHandsfree({ startCapture: async () => ({ stop() {} }), warm: () => { warms++; }, createDetector: () => createVoiceActivityDetector(),
      makeTurns: () => ({ start: async () => {}, cancel() {} }), output: () => output, port, sink: { user() {}, answer() {}, attach() {} }, request: () => ({}) });
    await h.start(); await wait(); h.stop();
  };
  await run(false); assert.equal(warms, 1, 'browser capture warms the node once per run');
  await run(true); assert.equal(warms, 1, 'the app transport leaves the warm-up to the phone');
}
console.log('Speech language checks passed: closed list, refused unknown code, preference in the app start and turn requests, read at each start, Automatic sends nothing');

// Speech output adapters: browser speechSynthesis (fake) and the app port (fake WebMessagePort) with one interface.
import assert from 'node:assert/strict';
import { browserOutput, appOutput, matchesLanguage } from '../web/speech-output.js';

assert.equal(matchesLanguage('it-IT', 'it'), true);
assert.equal(matchesLanguage('en_US', 'it'), false);

// Browser: no speechSynthesis at all is reported as unavailable, never a crash
assert.equal(browserOutput(undefined, undefined).isAvailable(), false);

// Browser with voices: a matching voice is chosen, a missing language is reported
const spoken = [];
class FakeUtterance { constructor(text) { this.text = text; } }
const synth = {
  voices: [{ name: 'Alice', lang: 'en-US' }, { name: 'Alba', lang: 'it-IT' }],
  getVoices() { return this.voices; },
  speak(utterance) { spoken.push(utterance); },
  cancelled: 0, cancel() { this.cancelled++; },
};
const browser = browserOutput(synth, FakeUtterance);
assert.equal(browser.isAvailable(), true);
assert.deepEqual(await browser.voices('it'), { available: true, voices: [{ name: 'Alba', lang: 'it-IT' }] });
assert.deepEqual(await browser.voices('de'), { available: false, voices: [] });
let ended = 0;
assert.equal(await browser.speak('Ciao.', 'it', () => ended++), true);
assert.equal(spoken[0].lang, 'it'); assert.equal(spoken[0].voice.name, 'Alba');
spoken[0].onend();
assert.equal(ended, 1);
browser.cancel();
assert.equal(synth.cancelled, 1);

// App: the port is the only way in; before attach nothing is available and nothing is sent
const app = appOutput();
assert.equal(app.isAvailable(), false);
assert.equal(await app.speak('Ciao.', 'it'), false);
const sent = [];
const port = { postMessage(json) { sent.push(JSON.parse(json)); }, close() { this.closed = true; }, onmessage: null };
app.attach(port);
assert.equal(app.isAvailable(), true);
const voicesPromise = app.voices('it');
const request = sent.at(-1);
assert.equal(request.kind, 'voices'); assert.equal(request.lang, 'it');
port.onmessage({ data: JSON.stringify({ id: request.id, kind: 'reply', ok: true, available: true, voices: ['it-it-x-a'] }) });
assert.deepEqual(await voicesPromise, { available: true, voices: ['it-it-x-a'], problem: '' });

const endedApp = [];
const speakPromise = app.speak('Ciao mondo.', 'it', () => endedApp.push('done'));
const speakRequest = sent.at(-1);
assert.equal(speakRequest.kind, 'speak'); assert.equal(speakRequest.text, 'Ciao mondo.');
port.onmessage({ data: JSON.stringify({ id: speakRequest.id, kind: 'reply', ok: true }) });
assert.equal(await speakPromise, true);
port.onmessage({ data: JSON.stringify({ kind: 'done', id: speakRequest.id }) });
assert.deepEqual(endedApp, ['done']);

app.cancel();
assert.equal(sent.at(-1).kind, 'cancel');
const long = app.speak('x'.repeat(5000), 'it');
assert.equal(sent.at(-1).text.length, 1000, 'text sent to the phone is capped');
port.onmessage({ data: JSON.stringify({ id: sent.at(-1).id, kind: 'reply', ok: true }) });
await long;
// The phone refuses a text because no voice model is active: the reason is kept for the page, once
const refused = app.speak('Ciao.', 'it');
port.onmessage({ data: JSON.stringify({ id: sent.at(-1).id, kind: 'reply', ok: false, problem: 'No voice model is active. Install one in Models.' }) });
assert.equal(await refused, false);
assert.equal(app.takeProblem(), 'No voice model is active. Install one in Models.');
assert.equal(app.takeProblem(), '');
// A failure while speaking arrives with the end event
const failing = app.speak('Ciao.', 'it', () => {});
port.onmessage({ data: JSON.stringify({ id: sent.at(-1).id, kind: 'reply', ok: true }) });
await failing;
port.onmessage({ data: JSON.stringify({ kind: 'done', id: sent.at(-1).id, problem: 'The voice failed.' }) });
assert.equal(app.takeProblem(), 'The voice failed.');
// The voice check reports the phone's reason when nothing can speak
const noVoice = app.voices('it');
port.onmessage({ data: JSON.stringify({ id: sent.at(-1).id, kind: 'reply', ok: true, available: false, voices: [], problem: 'No voice model is active. Install one in Models.' }) });
assert.equal((await noVoice).problem, 'No voice model is active. Install one in Models.');
port.onmessage({ data: 'not json' }); // malformed replies are ignored
console.log('Speech output checks passed: browser voice selection and missing-voice report, app port request/reply, cancel, text cap');

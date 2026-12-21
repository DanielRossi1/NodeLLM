// Voice choice (docs/speech.md, "Voice choice"): list validation, saved preference per kind, one-time fallback notice, the
// browser and app adapters applying the preference, and the Status residency line. Fake synth, fake port and fake profile store.
import assert from 'node:assert/strict';
import { parseVoices, chooseVoice, createVoicePreferences, validPreference, AUTOMATIC, MAXIMUM_VOICES } from '../web/speech-voice.js';
import { browserOutput, appOutput, withVoicePreference } from '../web/speech-output.js';
import { speechResidencyText } from '../web/status-hardware.js';

// List parsing: network and malformed entries dropped, duplicates dropped, quality clamped, capped.
const parsed = parseVoices([
  { id: 'it-local', name: 'Italian local', lang: 'it-IT', quality: 400 },
  { id: 'en-net', name: 'English network', lang: 'en-US', requiresNetwork: true },
  { id: 'it-local', name: 'Duplicate', lang: 'it-IT' },
  { id: 'bad-lang', name: 'bad', lang: 'english words' },
  { id: 'ctrl\u0001', name: 'control', lang: 'en' },
  { name: 'no id', lang: 'en' },
  'not an object', null,
  { id: 'de', name: 'Deutsch', lang: 'de-DE', quality: 99999 },
  { id: 'noname', name: 7, lang: 'fr' },
]);
assert.deepEqual(parsed.map(voice => voice.id), ['it-local', 'de', 'noname']);
assert.equal(parsed[1].quality, 1000);
assert.equal(parsed[2].name, 'noname');
assert.deepEqual(parseVoices(undefined), []);
assert.equal(parseVoices(Array.from({ length: MAXIMUM_VOICES + 20 }, (_, index) => ({ id: `v${index}`, name: `v${index}`, lang: 'en' }))).length, MAXIMUM_VOICES);
assert.equal(validPreference(AUTOMATIC), true);
assert.equal(validPreference('x'.repeat(201)), false);
assert.equal(validPreference('two\nlines'), false);

// Choice: a listed voice is used; a voice that disappeared falls back to automatic.
assert.deepEqual(chooseVoice(parsed, 'de'), { voice: parsed[1], fellBack: false });
assert.deepEqual(chooseVoice(parsed, 'gone'), { voice: null, fellBack: true });
assert.deepEqual(chooseVoice(parsed, AUTOMATIC), { voice: null, fellBack: false });

// Preferences: loaded per kind, invalid stored values become automatic, saves reach the store and the change hook.
const stored = { app: 'it-local', browser: 'bad\u0002' };
const saves = [];
const changes = [];
const store = { load: async () => stored, save: async (kind, id) => { saves.push([kind, id]); } };
const preferences = createVoicePreferences({ store, onChange: (kind, id) => changes.push([kind, id]) });
await preferences.load();
assert.equal(preferences.preferred('app'), 'it-local');
assert.equal(preferences.preferred('browser'), AUTOMATIC);
assert.deepEqual(changes.at(-2), ['app', 'it-local']);
assert.equal(preferences.takeFallbackNotice('app', false), '');
const first = preferences.takeFallbackNotice('app', true);
assert.match(first, /no longer installed/);
assert.equal(preferences.takeFallbackNotice('app', true), '', 'the fallback notice is shown once');
await preferences.save('browser', 'de');
assert.deepEqual(saves.at(-1), ['browser', 'de']);
assert.equal(preferences.preferred('browser'), 'de');
await assert.rejects(preferences.save('browser', 'line\nbreak'), /Choose a voice/);
await assert.rejects(preferences.save('tablet', 'x'), /Unknown voice kind/);
preferences.reset();
assert.equal(preferences.preferred('app'), AUTOMATIC);
const failingLoad = createVoicePreferences({ store: { load: async () => { throw new Error('offline'); }, save: async () => {} } });
assert.deepEqual(await failingLoad.load(), { app: AUTOMATIC, browser: AUTOMATIC });

// Browser adapter: local voices only, the saved voice is used by the adapter with the preference applied.
const spoken = [];
class FakeUtterance { constructor(text) { this.text = text; } }
const synth = {
  voices: [
    { name: 'Alice', voiceURI: 'alice-uri', lang: 'en-US', localService: true },
    { name: 'Cloud', voiceURI: 'cloud-uri', lang: 'en-US', localService: false },
    { name: 'Alba', voiceURI: 'alba-uri', lang: 'it-IT', localService: true },
  ],
  getVoices() { return this.voices; },
  speak(utterance) { spoken.push(utterance); },
  cancel() {},
};
const browser = browserOutput(synth, FakeUtterance);
const list = await browser.voiceList();
assert.deepEqual(list.voices.map(voice => voice.id), ['alice-uri', 'alba-uri'], 'network voices are not offered');
const browserPrefs = createVoicePreferences({ store: { load: async () => ({ browser: 'alice-uri' }), save: async () => {} } });
await browserPrefs.load();
const applied = withVoicePreference(browser, browserPrefs);
assert.equal(await applied.speak('Ciao.', 'it', () => {}), true);
assert.equal(spoken.at(-1).voice.name, 'Alice', 'the saved browser voice is used, not the language voice');
assert.equal((await applied.choice()).fellBack, false);
browserPrefs.reset();
await applied.speak('Ciao.', 'it', () => {});
assert.equal(spoken.at(-1).voice.name, 'Alba', 'automatic uses the answer language voice');
const gonePrefs = createVoicePreferences({ store: { load: async () => ({ browser: 'removed-uri' }), save: async () => {} } });
await gonePrefs.load();
const gone = withVoicePreference(browser, gonePrefs);
assert.equal((await gone.choice()).fellBack, true);
await gone.speak('Ciao.', 'it', () => {});
assert.equal(spoken.at(-1).voice.name, 'Alba', 'a saved voice that disappeared is replaced by the automatic voice');

// App adapter: voiceList is validated from the phone's reply; prefer sends the choice to the phone.
const sent = [];
const incoming = { postMessage(text) { sent.push(JSON.parse(text)); }, close() {}, onmessage: null };
const app = appOutput();
app.attach(incoming);
const pendingList = app.voiceList();
const request = sent.at(-1);
assert.equal(request.kind, 'voiceList');
incoming.onmessage({ data: JSON.stringify({ id: request.id, kind: 'reply', ok: true, voices: [
  { id: 'it-it-x-a', name: 'Italiano A', lang: 'it-IT', quality: 300, requiresNetwork: false },
  { id: 'net', name: 'Net', lang: 'it-IT', requiresNetwork: true },
] }) });
assert.deepEqual(await pendingList, { available: true, voices: [{ id: 'it-it-x-a', name: 'Italiano A', lang: 'it-IT', quality: 300 }] });
const pendingPrefer = app.prefer('it-it-x-a');
const preferRequest = sent.at(-1);
assert.equal(preferRequest.kind, 'prefer');
assert.equal(preferRequest.voice, 'it-it-x-a');
incoming.onmessage({ data: JSON.stringify({ id: preferRequest.id, kind: 'reply', ok: true }) });
assert.equal(await pendingPrefer, true);

// Status residency line: state, mode and the decision reason; nothing when no speech model is selected.
assert.equal(speechResidencyText({ activeId: null }), null);
assert.equal(speechResidencyText({ activeId: 'tiny', state: 'loaded', residencyMode: 'automatic',
  residencyDecision: { keepLoaded: true, reason: 'Automatic: fits with 1.4 GB margin' } }),
  'Loaded · keep loaded: Automatic · Automatic: fits with 1.4 GB margin');
assert.equal(speechResidencyText({ activeId: 'tiny', state: 'on_demand', residencyMode: 'always', residencyDecision: {} }),
  'On demand · keep loaded: Always · RAM plan unavailable');

console.log('speech voice checks passed: list parsing, preference per kind, fallback once, browser and app adapters, Status residency line');

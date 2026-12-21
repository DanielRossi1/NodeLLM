// Speech output adapters behind one interface:
//   isAvailable(), voices(lang) -> Promise<{available, voices}>, voiceList() -> Promise<{available, voices: [{id,name,lang,quality}]}>,
//   speak(sentence, lang, onEnd, voiceId?) -> Promise<boolean>, cancel(), prefer(voiceId) (app only)
// currentOutput() applies the user's saved voice per kind (speech-voice.js); a saved voice the device no longer lists is automatic.
// Browser: window.speechSynthesis. App: the Android WebMessagePort posted only to https://nodellm.local (same pattern as the
// master channel; no JavascriptInterface), which speaks with the app's own voice model (the platform TextToSpeech only when the phone has one and no app voice is active).

const ORIGIN = 'https://nodellm.local';
const HANDSHAKE = 'nodellm:speech-port';
const REQUEST_MILLIS = 5000;

import { AUTOMATIC, chooseVoice, onVoicePreferenceChange, parseVoices, voicePreferences } from './speech-voice.js';
import { nodeVoice } from './node-voice.js';
import * as native from './native.js';

export const MAXIMUM_SPEECH_TEXT = 1000;

export function languageBase(tag) { return String(tag ?? '').trim().toLowerCase().split(/[-_]/)[0]; }
export function matchesLanguage(voiceLanguage, lang) { const wanted = languageBase(lang); return wanted !== '' && languageBase(voiceLanguage) === wanted; }

/** window.speechSynthesis. Voices load asynchronously in some browsers; a missing voice for a language is reported, never silently replaced. */
export function browserOutput(synth = globalThis.speechSynthesis, Utterance = globalThis.SpeechSynthesisUtterance) {
  const voicesNow = () => synth?.getVoices?.() ?? [];
  return {
    kind: 'browser',
    isAvailable: () => !!synth && typeof Utterance === 'function',
    async voices(lang) {
      const all = voicesNow();
      const matching = lang ? all.filter(voice => matchesLanguage(voice.lang, lang)) : all;
      return { available: lang ? matching.length > 0 : all.length > 0, voices: matching.map(voice => ({ name: voice.name, lang: voice.lang })) };
    },
    async voiceList() {
      const all = voicesNow().map(voice => ({ id: voice.voiceURI || voice.name, name: voice.name, lang: voice.lang, requiresNetwork: voice.localService === false }));
      return { available: all.length > 0, voices: parseVoices(all) };
    },
    async speak(sentence, lang, onEnd = () => {}, voiceId = AUTOMATIC) {
      if (!this.isAvailable()) return false;
      const utterance = new Utterance(sentence);
      if (lang) utterance.lang = lang;
      const chosen = voicesNow().find(candidate => (candidate.voiceURI || candidate.name) === voiceId);
      const voice = chosen ?? (lang ? voicesNow().find(candidate => matchesLanguage(candidate.lang, lang)) : null);
      if (voice) utterance.voice = voice;
      utterance.onend = () => onEnd();
      utterance.onerror = () => onEnd();
      synth.speak(utterance);
      return true;
    },
    cancel() { synth?.cancel?.(); },
  };
}

/** The phone's voice (app voice model first), reached through the port that the app posts after each load of the local page. */
export function appOutput() {
  let port = null, sequence = 0;
  const pending = new Map(), ends = new Map();
  let problem = '';
  const request = (payload, timeout = REQUEST_MILLIS) => new Promise((resolve, reject) => {
    if (!port) { reject(new Error('The phone speech service is not connected.')); return; }
    const id = ++sequence;
    const timer = setTimeout(() => { pending.delete(id); reject(new Error('The phone speech service did not answer.')); }, timeout);
    pending.set(id, { resolve: reply => { clearTimeout(timer); resolve(reply); }, reject });
    port.postMessage(JSON.stringify({ id, ...payload }));
  });
  const receive = event => {
    let message;
    try { message = JSON.parse(event.data); } catch { return; }
    if (message?.kind === 'done') {
      if (typeof message.problem === 'string' && message.problem) problem = message.problem;
      ends.get(message.id)?.(); ends.delete(message.id); return;
    }
    const entry = pending.get(message?.id);
    if (!entry) return;
    pending.delete(message.id);
    entry.resolve(message);
  };
  return {
    kind: 'app',
    attach(incoming) {
      port?.close?.();
      port = incoming;
      port.onmessage = receive;
    },
    isAvailable: () => port !== null,
    async voices(lang) {
      const reply = await request({ kind: 'voices', lang });
      return { available: reply.available === true, voices: Array.isArray(reply.voices) ? reply.voices : [], problem: typeof reply.problem === 'string' ? reply.problem : '' };
    },
    async voiceList() {
      const reply = await request({ kind: 'voiceList' });
      const voices = parseVoices(reply.voices);
      return { available: reply.ok === true && voices.length > 0, voices };
    },
    /** The phone speaks with the voice set by prefer(); the id argument is accepted for the common adapter shape. */
    async prefer(voiceId) {
      const reply = await request({ kind: 'prefer', voice: voiceId });
      return reply.ok === true;
    },
    async speak(sentence, lang, onEnd = () => {}) {
      if (!port) return false;
      const reply = await request({ kind: 'speak', text: sentence.slice(0, MAXIMUM_SPEECH_TEXT), lang });
      if (reply.ok !== true) { problem = typeof reply.problem === 'string' ? reply.problem : ''; return false; }
      ends.set(reply.id, onEnd);
      return true;
    },
    cancel() { if (port) { port.postMessage(JSON.stringify({ id: ++sequence, kind: 'cancel' })); ends.clear(); } },
    /** The reason the phone gave for a refused or failed text (once), or ''. */
    takeProblem() { const taken = problem; problem = ''; return taken; },
  };
}

const app = appOutput();
globalThis.addEventListener?.('message', event => {
  if (event.source != null && event.source !== globalThis) return;
  if (globalThis.location?.origin !== ORIGIN || event.data !== HANDSHAKE || event.ports?.length !== 1) return;
  app.attach(event.ports[0]);
  app.prefer(voicePreferences.preferred('app')).catch(() => {});
});

/**
 * The device's output with the user's saved voice applied: each speak uses the preferred voice of this kind, falling back to the
 * automatic language voice when the device no longer lists it. voices(lang) also reports the choice (choice.fellBack).
 */
export function withVoicePreference(output, preferences = voicePreferences) {
  return {
    kind: output.kind,
    isAvailable: () => output.isAvailable(),
    voices: lang => output.voices(lang),
    voiceList: () => output.voiceList(),
    async choice() { return chooseVoice((await output.voiceList()).voices, preferences.preferred(output.kind)); },
    speak: (sentence, lang, onEnd) => output.speak(sentence, lang, onEnd, preferences.preferred(output.kind)),
    cancel: () => output.cancel(),
    takeProblem: () => output.takeProblem?.() ?? '',
  };
}

/** An output that cannot speak: the app page without its speech port has no browser voice either (the phone's own voices are the app's). */
export const SILENT_OUTPUT = Object.freeze({ kind: 'none', isAvailable: () => false, voices: async () => ({ available: false, voices: [] }),
  voiceList: async () => ({ available: false, voices: [] }), choice: async () => ({ voice: null, fellBack: false }), speak: async () => false, cancel() {} });

/**
 * Which voice speaks, in this order: the app's phone voice when the app connected its port; the node's voice model when it is active
 * (LAN browsers only; `prefer: 'node'` is the turn's own `speak` event saying so); the browser's speechSynthesis on LAN browsers only.
 * Inside the app page nothing else is used, so the browser's engine never speaks on the phone.
 */
export function currentOutput({ prefer = '' } = {}) {
  if (app.isAvailable()) return withVoicePreference(app);
  if (native.available()) return SILENT_OUTPUT;
  if (prefer === 'node' || nodeVoice.isAvailable()) return nodeVoice;
  return withVoicePreference(browserOutput());
}

/** Pushes the saved app voice to the phone whenever it loads or changes (the phone keeps it for hands-free too). */
onVoicePreferenceChange((kind, id) => { if (kind === 'app' && app.isAvailable()) app.prefer(id).catch(() => {}); });

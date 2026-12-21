// Dictation transports. One interface, two implementations, chosen by where the page runs:
//   transport.availability() -> {ok, reason}      synchronous: can dictation work right now, and if not why
//   transport.start({language}) -> Promise<void>   begins capturing
//   transport.stop() -> Promise<string>            ends capture and resolves with the final transcript (rejects with DictationError)
//   transport.cancel()                              discards the audio; nothing is transcribed
//   transport.onLevel(listener) -> unsubscribe      microphone level 0..1
//   transport.onFailure(listener) -> unsubscribe    a failure while recording (the phone lost the microphone)
//   transport.onAutoStop(listener) -> unsubscribe   the phone ended the recording by itself (its cap); its transcript waits for stop()
//   transport.maxRecordingMs() -> number|null       the phone's own recording limit, when it advertises one
//
// App (the master's WebView): the page only talks to the phone over the WebMessagePort (JSON, no multipart); capture,
// transcription and the queue job are native: {dictation.start|stop|cancel} out, {dictation.level|transcript|error} in.
// LAN browser: capture in the page (voice-capture.js), one WAV, one POST /v1/audio/transcriptions: a single queued STT job.
import { DictationError, DICTATION_MESSAGES, fromNode, fromPhone, speechUnavailableText } from './dictation-errors.js';
import { encodeWav, joinSamples, rms, VOICE_RATE } from './voice-audio.js';
import { levelOfDb } from './voice-vad.js';

export const APP_UNAVAILABLE_REASON = 'Dictation in the app is coming soon.';
export const TRANSCRIPTION_WAIT_MS = 90000;
export const MINIMUM_SPEECH_SAMPLES = VOICE_RATE * 0.25; // under a quarter of a second cannot hold a word

const listeners = () => { const set = new Set(); return { add: listener => { set.add(listener); return () => set.delete(listener); }, emit: value => { for (const listener of [...set]) listener(value); } }; };
const levelOfRms = value => levelOfDb(value > 0 ? 20 * Math.log10(value) : -120);

/**
 * port: {available, send, subscribe} (voice-port.js). The phone advertises the feature with {type:'dictation.capability',
 * available}; the page asks with {type:'dictation.query'}. Until it says yes dictation is unavailable: no fake success.
 */
export function createAppTransport({ port, setTimer = setTimeout, clearTimer = clearTimeout, waitMs = TRANSCRIPTION_WAIT_MS }) {
  let capable = false, capabilityReason = '', capabilityCode = '', phoneMaxMs = null, waiter = null, recording = false, timer = null, held = null;
  const levels = listeners(), failures = listeners(), changes = listeners(), autoStops = listeners();
  const settle = (action, value) => { clearTimer(timer); const current = waiter; waiter = null; recording = false; current?.[action](value); };
  // An outcome the phone sends with nobody waiting (its own cap, or before stop() reached the transport) is held for the next stop().
  const unsubscribePort = port.subscribe(message => {
    switch (message.type) {
      case 'dictation.capability':
        capable = message.available === true;
        // The phone's stable code and its text replace the generic "coming soon" wording; neither keeps it. The code's own
        // reason field is not text, so only the detail is shown.
        capabilityReason = !capable && (message.code || message.detail) ? speechUnavailableText({ code: message.code, text: message.detail }) : '';
        capabilityCode = capable ? '' : String(message.code ?? '');
        phoneMaxMs = Number.isFinite(message.maxMs) && message.maxMs > 0 ? message.maxMs : null;
        changes.emit(capable);
        break;
      case 'dictation.level': if (Number.isFinite(message.dbfs)) levels.emit(levelOfDb(message.dbfs)); break;
      case 'dictation.transcript': {
        const outcome = { text: String(message.text ?? '') };
        if (waiter) { settle('resolve', outcome.text); break; }
        held = outcome;
        if (recording) { recording = false; autoStops.emit(); }
        break;
      }
      case 'dictation.error': {
        const error = fromPhone(message);
        if (waiter) settle('reject', error);
        else if (recording) { recording = false; failures.emit(error); }
        else held = { error };
        break;
      }
      default: break;
    }
  });
  return {
    kind: 'app',
    availability() {
      if (!port.available()) return { ok: false, reason: APP_UNAVAILABLE_REASON };
      if (!capable) return { ok: false, reason: capabilityReason || APP_UNAVAILABLE_REASON };
      return { ok: true, reason: '' };
    },
    query() { port.send({ type: 'dictation.query' }); },
    /** True while the phone reports its speech model is still loading: transient, the page asks again on its own. */
    starting: () => capabilityCode === 'STARTING',
    async start({ language, session } = {}) {
      held = null; // a held outcome belongs to an earlier recording
      recording = true;
      if (!port.send({ type: 'dictation.start', ...(language ? { language } : {}), ...(session ? { session } : {}) })) { recording = false; throw new DictationError('FAILED', APP_UNAVAILABLE_REASON); }
    },
    stop() {
      if (held) {
        const outcome = held;
        held = null; recording = false;
        return outcome.error ? Promise.reject(outcome.error) : Promise.resolve(outcome.text);
      }
      return new Promise((resolve, reject) => {
        waiter = { resolve, reject };
        timer = setTimer(() => { if (waiter) { port.send({ type: 'dictation.cancel' }); settle('reject', new DictationError('TIMEOUT')); } }, waitMs);
        recording = false;
        if (!port.send({ type: 'dictation.stop' })) settle('reject', new DictationError('FAILED', APP_UNAVAILABLE_REASON));
      });
    },
    cancel() {
      recording = false; held = null;
      if (waiter) { clearTimer(timer); waiter = null; } // a late transcript is dropped: nobody waits for it
      port.send({ type: 'dictation.cancel' });
    },
    maxRecordingMs: () => phoneMaxMs,
    /** Detaches from the voice port: a page that is left must not leave its transport listening for the rest of the session. */
    dispose() { unsubscribePort?.(); },
    onLevel: levels.add, onFailure: failures.add, onChange: changes.add, onAutoStop: autoStops.add,
  };
}

/**
 * startCapture: voice-capture.js. post(wav Blob, language, session) -> Promise<string>: the node call (see nodeTranscribe).
 * secure/supported are read at call time so the check follows the page.
 */
export function createBrowserTransport({ startCapture, post, warm = () => {}, secure = () => globalThis.isSecureContext !== false, supported = () => typeof globalThis.navigator?.mediaDevices?.getUserMedia === 'function', serviceReason = () => '' }) {
  let blocks = [], capture = null, language = '', session = '', inflight = null;
  const levels = listeners(), failures = listeners();
  return {
    kind: 'browser',
    availability() {
      if (!secure()) return { ok: false, reason: DICTATION_MESSAGES.INSECURE };
      if (!supported()) return { ok: false, reason: DICTATION_MESSAGES.UNSUPPORTED };
      const reason = serviceReason();
      return reason ? { ok: false, reason } : { ok: true, reason: '' };
    },
    async start(options = {}) {
      blocks = []; language = options.language || ''; session = options.session || '';
      try { warm(); } catch { /* a warm-up is a hint: the recording starts either way */ }
      try { capture = await startCapture({ onSamples: samples => { blocks.push(samples); levels.emit(levelOfRms(rms(samples))); } }); }
      catch (error) { throw new DictationError('FAILED', error.message); }
    },
    async stop() {
      capture?.stop(); capture = null;
      const samples = joinSamples(blocks); blocks = [];
      let peak = 0;
      for (let index = 0; index < samples.length; index++) peak = Math.max(peak, Math.abs(samples[index]));
      if (samples.length && peak === 0) throw new DictationError('MIC_MUTED');
      if (samples.length < MINIMUM_SPEECH_SAMPLES) throw new DictationError('NO_SPEECH');
      const controller = typeof AbortController === 'function' ? new AbortController() : null;
      inflight = controller;
      try { return await post(new Blob([encodeWav(samples)], { type: 'audio/wav' }), language, session, controller?.signal); }
      finally { if (inflight === controller) inflight = null; }
    },
    /** Discards a recording, or abandons a transcription already posted: the request is aborted and its late answer is never used. */
    cancel() { capture?.stop(); capture = null; blocks = []; inflight?.abort(); inflight = null; },
    onLevel: levels.add, onFailure: failures.add,
  };
}

export const WARM_MIN_GAP_MS = 10000;

/**
 * The warm-up hint of a page that is about to record: one empty POST that has the node load and exercise its speech engine while the person
 * speaks, so the first transcription is not the slow one. Fire and forget: it never throws, never waits for the model, and a page asks at
 * most once per [minGapMs] (the node limits it too). Any failure is ignored: transcribing works without it.
 */
export function nodeWarm(client, { now = Date.now, minGapMs = WARM_MIN_GAP_MS } = {}) {
  let last = -Infinity;
  return () => {
    const at = now();
    if (at - last < minGapMs) return Promise.resolve(false);
    last = at;
    return Promise.resolve().then(() => client('/v1/audio/transcriptions/warm', { method: 'POST' })).then(response => response?.ok === true, () => false);
  };
}

/** The node call of the LAN transport: one multipart POST, answered after the queued STT job. client is api.rawClient(). */
export function nodeTranscribe(client, { waitMs = TRANSCRIPTION_WAIT_MS, setTimer = setTimeout, clearTimer = clearTimeout } = {}) {
  return async (file, requested = '', session = '', signal = null) => {
    const form = new FormData();
    form.append('file', file, 'dictation.wav');
    if (requested) form.append('language', requested); // omitted: the node applies the caller's saved speech preference
    if (session) form.append('session', session); // one id per dictation conversation: the node keeps the language it detected first
    form.append('response_format', 'json');
    // The page never waits longer than waitMs for the node: a lost connection or a stuck queue ends with TIMEOUT, not a page that waits for ever.
    const controller = typeof AbortController === 'function' ? new AbortController() : null;
    let timedOut = false;
    const timer = setTimer(() => { timedOut = true; controller?.abort(); }, waitMs);
    const onAbort = () => controller?.abort();
    signal?.addEventListener?.('abort', onAbort, { once: true });
    if (signal?.aborted) controller?.abort();
    try {
      let response;
      try { response = await client('/v1/audio/transcriptions', { method: 'POST', body: form, ...(controller ? { signal: controller.signal } : {}) }); }
      catch (error) { throw timedOut ? new DictationError('TIMEOUT') : new DictationError('FAILED', error.message); }
      const body = await response.json().catch(() => ({}));
      if (!response.ok) throw fromNode(response.status, body);
      return String(body.text ?? '');
    } finally { clearTimer(timer); signal?.removeEventListener?.('abort', onAbort); }
  };
}

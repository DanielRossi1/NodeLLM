// The node's own voice model for LAN browsers: POST /v1/audio/speech (a synthesis job in the node's global queue, under the
// caller's key, so a client never gets master priority) and playback of the returned WAV with an audio element.
// Sentences are fetched in order with at most LOOKAHEAD requests in flight: the first audio starts after the first sentence
// alone, the next is synthesised while the previous plays, and a cancel aborts the requests and stops the audio at once.
// Not available inside the app (its page has no key and the native bridge carries text only): the app speaks with its own voices.
import * as api from './api.js';
import * as native from './native.js';

export const NO_VOICE_MESSAGE = 'No voice model is active. Install one in Models.';
export const LOOKAHEAD = 2;
/** An audio element that never reports its end (a stalled decoder) must not hold the queue: its own duration plus this slack, or START_GUARD_MS until the duration is known. */
export const END_SLACK_MS = 5000, START_GUARD_MS = 20000;

export function createNodeVoice({
  client = () => api.rawClient(), capabilities = () => api.sessionClient()('/api/capabilities'),
  connected = () => api.connected(), inApp = () => native.available(),
  createAudio = url => new Audio(url), urls = globalThis.URL, AbortControllerClass = globalThis.AbortController,
  setTimer = globalThis.setTimeout, clearTimer = globalThis.clearTimeout,
} = {}) {
  let reading = null, status = { available: false, languages: [] }, epoch = 0, playing = null, problem = '';
  let queue = [];

  const usable = () => status.available === true && !inApp();

  async function refresh() {
    if (!connected() || inApp()) { status = { available: false, languages: [] }; return false; }
    try {
      const tts = (await capabilities())?.textToSpeech;
      status = { available: tts?.available === true, languages: Array.isArray(tts?.languages) ? tts.languages : [] };
    } catch { status = { available: false, languages: [] }; }
    return status.available;
  }

  async function synthesise(item, mine) {
    const language = item.lang && status.languages.includes(String(item.lang).split(/[-_]/)[0].toLowerCase()) ? String(item.lang).split(/[-_]/)[0].toLowerCase() : undefined;
    const body = { input: item.text, response_format: 'wav', normalize: true, ...(language ? { language } : {}),
      ...(item.voice ? { voice: item.voice } : {}), ...(item.speed ? { speed: item.speed } : {}) };
    try {
      const response = await client()('/v1/audio/speech', { method: 'POST', body: JSON.stringify(body), signal: item.abort.signal, headers: { 'Content-Type': 'application/json' } });
      if (!response.ok) {
        const reply = await response.json().catch(() => ({}));
        throw new Error(reply.message || `The node could not synthesise speech (HTTP ${response.status}).`);
      }
      const blob = await response.blob();
      if (mine === epoch) item.blob = blob;
    } catch (error) {
      if (mine === epoch) item.failure = error?.name === 'AbortError' ? 'The speech request was interrupted.' : (error?.message || 'The node could not synthesise speech.');
    }
    if (mine === epoch) { item.ready = true; pump(mine); }
  }

  /** Starts the fetches that fit the look-ahead (buffered audio counts too). */
  function fill(mine) {
    let inFlight = 0;
    for (const item of queue) {
      if (item.ready) { inFlight++; continue; }
      if (!item.started) { if (inFlight >= LOOKAHEAD) break; item.started = true; item.abort = new AbortControllerClass(); synthesise(item, mine); }
      inFlight++;
    }
  }

  /** Fetches ahead, then plays the head of the queue when its audio is ready. */
  function pump(mine) {
    if (mine !== epoch) return;
    fill(mine);
    const head = queue[0];
    if (playing || !head?.ready) return;
    queue.shift();
    fill(mine);
    if (head.failure || !head.blob) { problem = head.failure || problem; finish(head, mine); return; }
    const url = urls.createObjectURL(head.blob), audio = createAudio(url);
    playing = { audio, url, timer: null };
    const done = failure => { if (playing?.audio !== audio) return; release(); if (failure) problem = failure; finish(head, mine); };
    const guard = ms => { if (playing?.audio !== audio) return; clearTimer(playing.timer); playing.timer = setTimer(() => done('The audio stopped before it finished.'), ms); };
    guard(START_GUARD_MS);
    audio.onloadedmetadata = () => { if (Number.isFinite(audio.duration) && audio.duration > 0) guard(audio.duration * 1000 + END_SLACK_MS); };
    audio.onended = () => done('');
    audio.onerror = () => done('The audio could not be played.');
    Promise.resolve(audio.play?.()).catch(error => done(error?.name === 'NotAllowedError' ? 'The browser blocked audio playback. Tap the page and try again.' : 'The audio could not be played.'));
  }

  function release() {
    if (!playing) return;
    const { audio, url, timer } = playing; playing = null;
    clearTimer(timer);
    audio.onended = audio.onerror = audio.onloadedmetadata = null;
    try { audio.pause?.(); } catch { /* already stopped */ }
    try { urls.revokeObjectURL(url); } catch { /* already released */ }
  }

  function finish(item, mine) {
    if (mine !== epoch) return;
    try { item.onEnd?.(); } finally { pump(mine); }
  }

  return {
    kind: 'node',
    refresh,
    isAvailable: usable,
    /** The model speaks the languages it lists; an unlisted one is spoken in the model's default language (never a silent skip). */
    async voices() { return { available: usable(), voices: [] }; },
    async voiceList() { return { available: usable(), voices: [] }; },
    async choice() { return { voice: null, fellBack: false }; },
    /** Queues one sentence. Resolves true when accepted; onEnd runs once after its audio played or failed (never after cancel()). */
    async speak(sentence, lang, onEnd = () => {}, options = {}) {
      // The turn's own speak event may arrive before the capabilities were read: only the app page and a missing sign-in refuse here.
      if (inApp() || !connected() || !String(sentence ?? '').trim()) return false;
      const mine = epoch; // a cancel while the first read is pending must also drop this sentence
      if (!reading) reading = refresh();
      await reading; // every sentence waits for the same read, so their order is kept; the answer language is sent only when the model lists it
      if (mine !== epoch) return false;
      queue.push({ text: String(sentence), lang, onEnd, voice: options?.voice, speed: options?.speed, started: false, ready: false, blob: null, failure: '' });
      pump(epoch);
      return true;
    },
    cancel() {
      epoch++;
      for (const item of queue) { try { item.abort?.abort(); } catch { /* settled */ } }
      queue = []; release();
    },
    /** The reason the last sentence could not be spoken, once. */
    takeProblem() { const text = problem; problem = ''; return text; },
    reset() { this.cancel(); reading = null; status = { available: false, languages: [] }; problem = ''; },
  };
}

export const nodeVoice = createNodeVoice();
api.onUserReset(() => nodeVoice.reset());

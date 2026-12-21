// Read-aloud controller for the manual "Read aloud" action of a message: a finished answer is cleaned, cut into sentences and
// queued in order. A normal chat never speaks by itself (owner's rule: the model talks only in live / hands-free mode, see
// handsfree.js); cancel() stops everything queued (new message, Stop, chat switch, sign-out).
import { speakableText, splitSentences, detectLanguage } from './speech-text.js';
import { currentOutput } from './speech-output.js';
import { planChunks } from './speech-sentences.js';
import { nodeVoice, NO_VOICE_MESSAGE } from './node-voice.js';
import { voicePreferences } from './speech-voice.js';
import * as api from './api.js';

const LANGUAGE_NAMES = { it: 'Italian', en: 'English', es: 'Spanish', fr: 'French', de: 'German', pt: 'Portuguese', ja: 'Japanese', zh: 'Chinese', ru: 'Russian', ar: 'Arabic' };

/** True when the markdown has code, formulas or tables: the voice skips them, and the player says so instead of reading symbols. */
export function skipsNonProse(markdown = '') {
  return /^\s*(`{3,}|~{3,})/m.test(markdown) || /\$\$|\\\[|\\\(/.test(markdown) || /^\s*\|.*\|\s*$/m.test(markdown);
}

/**
 * One reader at a time. State: idle -> preparing (until the first sentence is accepted) -> speaking (until the last one ends)
 * -> idle; a failure goes to error with a plain-language notice. `key` names what is being read (the message), so the UI can
 * mark it and offer "Stop reading" for it.
 */
export function createSpeechReader({ output = currentOutput } = {}) {
  let epoch = 0, pending = 0, queueing = false, notice = '', failed = false, key = null, skipped = false, started = false;
  const listeners = new Set();
  const status = () => failed ? 'error' : queueing && !started ? 'preparing' : pending > 0 || queueing ? 'speaking' : 'idle';
  const snapshot = () => ({ status: status(), speaking: pending > 0 || queueing, notice, key: status() === 'idle' || status() === 'error' ? null : key, skipped: skipped && (pending > 0 || queueing) });
  const emit = () => { const state = snapshot(); for (const listener of listeners) listener(state); };
  const fail = text => { queueing = false; failed = true; notice = text; emit(); return { ok: false, message: text }; };

  /** Queues the sentences of one finished text. The voice is checked first, so a missing voice is reported, not replaced. */
  async function queue(text, { language = '' } = {}) {
    const mine = epoch; // before any await: a Stop or another Read aloud during the node-voice refresh must end this one
    const speakable = speakableText(text), sentences = planChunks(splitSentences(speakable));
    if (!sentences.length) return fail('There is no text to read aloud. Code, formulas and tables are skipped.');
    skipped = skipsNonProse(text); started = false; queueing = true; emit();
    let device = output();
    if (!device.isAvailable() && await nodeVoice.refresh()) device = output(); // the node's voice model may have become active since sign-in
    if (mine !== epoch) return { ok: false, message: '' };
    if (!device.isAvailable()) return fail(NO_VOICE_MESSAGE);
    const lang = language || detectLanguage(speakable);
    const check = await device.voices(lang).catch(error => ({ available: false, error }));
    if (mine !== epoch) return { ok: false, message: '' };
    if (!check.available) return fail(check.problem || `No ${LANGUAGE_NAMES[lang] ?? 'matching'} voice is installed. Install one in Models.`);
    const choice = await Promise.resolve(device.choice?.()).catch(() => null) ?? { fellBack: false };
    const fallback = voicePreferences.takeFallbackNotice(device.kind, choice.fellBack);
    for (const sentence of sentences) {
      if (mine !== epoch) return { ok: false, message: '' };
      pending++;
      const ended = () => { if (mine === epoch) { pending = Math.max(0, pending - 1); const problem = device.takeProblem?.(); if (problem) { failed = true; notice = problem; } emit(); } };
      const accepted = await device.speak(sentence, lang, ended).catch(() => false);
      if (mine !== epoch) return { ok: false, message: '' };
      if (!accepted) { pending = Math.max(0, pending - 1); return fail(device.takeProblem?.() || 'The speech service did not accept the text. Try again in a moment.'); }
      started = true; emit(); // the first accepted sentence turns "preparing" into "speaking"
    }
    queueing = false; notice = fallback; emit();
    return { ok: true, message: fallback };
  }

  return {
    /** Manual action from the message menu: stops what is playing (one reader at a time), then reads this answer. */
    readAloud(text, readKey = null) { this.cancel(); key = readKey; return queue(text); },
    cancel() {
      const idle = status() === 'idle' && !notice;
      epoch++; pending = 0; started = false; queueing = false; failed = false; notice = ''; key = null; skipped = false; output().cancel();
      if (!idle) emit();
    },
    /** Sign-out or another key: whatever is queued stops. */
    reset() { this.cancel(); },
    /** Loads the voice preferences and the node voice for the signed-in user. */
    async restore() { await voicePreferences.load().catch(() => {}); await nodeVoice.refresh(); emit(); },
    subscribe(listener) { listeners.add(listener); listener(snapshot()); return () => listeners.delete(listener); },
    isReading: readKey => { const state = snapshot(); return state.key !== null && state.key === readKey; },
    state: snapshot,
    /** Closes the error notice without touching anything that plays. */
    dismiss() { if (failed) { failed = false; notice = ''; emit(); } },
    /** Player pill: shown while preparing, speaking or after a failure; Stop cancels, and the notice is announced once by its live region. */
    bindPlayer(pill) {
      if (!pill) return () => {};
      const label = pill.querySelector('[data-speech-label]'), stop = pill.querySelector('#speech-stop');
      const hide = () => this.cancel();
      stop.onclick = () => (failed ? this.dismiss() : this.cancel());
      const onHidden = () => { if (globalThis.document?.visibilityState === 'hidden') hide(); };
      globalThis.document?.addEventListener?.('visibilitychange', onHidden);
      globalThis.addEventListener?.('pagehide', hide);
      const off = this.subscribe(state => {
        pill.hidden = state.status === 'idle';
        pill.dataset.state = state.status;
        label.textContent = state.status === 'error' ? state.notice : state.status === 'preparing' ? 'Preparing voice…' : state.status === 'speaking' ? (state.skipped ? 'Reading aloud (code and tables skipped)' : 'Reading aloud') : '';
        stop.textContent = state.status === 'error' ? 'Dismiss' : 'Stop';
        stop.setAttribute('aria-label', state.status === 'error' ? 'Dismiss message' : 'Stop reading aloud');
      });
      return () => { off(); globalThis.document?.removeEventListener?.('visibilitychange', onHidden); globalThis.removeEventListener?.('pagehide', hide); };
    },
    notice: () => notice,
  };
}

export const speech = createSpeechReader();
api.onUserReset(() => speech.reset());

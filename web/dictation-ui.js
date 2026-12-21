// Dictation in the composer: the microphone button (Pointer Events, keyboard) and the recording bar inside the text island.
// DOM wiring only; the gestures are dictation-machine.js, the effects dictation-controller.js, the audio path dictation-transport.js.
import * as api from './api.js';
import * as native from './native.js';
import { voicePort } from './voice-port.js';
import { startCapture } from './voice-capture.js';
import { speechLanguage } from './speech-language.js';
import { voiceSend } from './voice-send.js';
import { speech } from './speech-reader.js';
import { speechSession } from './speech-session.js';
import { createDictation } from './dictation-controller.js';
import { insertTranscript } from './dictation-machine.js';
import { createAppTransport, createBrowserTransport, nodeTranscribe, nodeWarm } from './dictation-transport.js';
import { speechUnavailableText } from './dictation-errors.js';
import { sync as syncAction, micPressEngages } from './composer-action.js';

export const formatElapsed = milliseconds => {
  const seconds = Math.floor(milliseconds / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
};
/** While the speech model loads (STARTING) the page asks again after this delay, at most this many times in a row. */
export const STARTING_RETRY_MS = 2000;
export const STARTING_RETRY_LIMIT = 15;
const HANDSFREE_BUSY = 'Stop hands-free before you dictate: both use the microphone.';
const DICTATION_BUSY = 'Finish the dictation before you start hands-free.';

/** Chooses the transport of this page: the phone's own capture inside the app, the browser microphone and the node API elsewhere. */
export const chooseTransport = () => native.available()
  ? createAppTransport({ port: voicePort })
  : createBrowserTransport({ startCapture, warm: nodeWarm((path, options) => api.rawClient()(path, options)), post: (file, language, session, signal) => nodeTranscribe(api.rawClient())(file, language, session, signal) });

/** A genuine user gesture: a trusted event. Scripted pointer or key events never start a recording (same rule as hands-free). */
export const isUserGesture = event => event?.isTrusted === true;

/**
 * isUserGesture(event) gates every start; connected() says whether the node session exists (sign-in is asked otherwise).
 * Both are injectable so the checks can drive the handlers without a browser.
 */
/**
 * sendsAtOnce() -> boolean: the voice message preference (voice-send.js); true sends each finished transcript through the composer's
 * own submit (the same path as Send), false puts it into the text box. Read when a transcript arrives, not when recording starts.
 */
/** How long a dictation notice stays on screen. */
const NOTE_MILLIS = 6000;
export function bindDictation({ openLogin, note: showNote, root = globalThis.document, transport = chooseTransport(), language = () => speechLanguage.current(), session = () => speechSession.id(), sendsAtOnce = () => voiceSend.current(), isUserGesture: gesture = isUserGesture, connected = () => api.connected(), setTimer = setTimeout, clearTimer = clearTimeout, setNoteTimer = setTimeout, clearNoteTimer = clearTimeout }) {
  const find = selector => root.querySelector(selector);
  const mic = find('#dictate'), composer = find('#composer'), input = find('#prompt'), bar = find('#dictation-bar');
  if (!mic || !composer || !input || !bar) return () => {};
  const timer = find('#dictation-timer'), meter = find('#dictation-meter'), hint = find('#dictation-hint'), live = find('#dictation-live');
  const trash = find('#dictation-trash'), done = find('#dictation-done'), send = find('#composer [type=submit]');
  let speechReason = '', speechStarting = false, mounted = true;
  // A spoken-input notice ("Nothing was heard") is guidance for the moment, not a standing error: it clears after a few seconds and when hands-free starts.
  let noteTimer = null;
  const note = text => { clearNoteTimer(noteTimer); noteTimer = null; showNote(text); if (text) { noteTimer = setNoteTimer(() => { noteTimer = null; showNote(''); }, NOTE_MILLIS); noteTimer?.unref?.(); } };
  let startingTries = 0, startingTimer = null;

  // Hands-free announces its shown state with 'handsfree-change' (handsfree-ui.js); the panel is never read.
  let handsfreeOn = false;
  const onHandsfreeChange = event => { handsfreeOn = event.detail?.active === true; if (handsfreeOn) note(''); };
  root.addEventListener?.('handsfree-change', onHandsfreeChange);
  const view = {
    render({ state, elapsedMs }) {
      composer.dataset.dictation = state;
      bar.hidden = state === 'idle';
      mic.setAttribute('aria-pressed', String(state === 'holding'));
      if (timer) timer.textContent = state === 'transcribing' ? 'Transcribing…' : formatElapsed(elapsedMs);
      if (hint) hint.hidden = state !== 'holding';
      if (trash) trash.hidden = state !== 'locked' && state !== 'transcribing'; // while transcribing it abandons the wait
      if (done) done.hidden = state !== 'locked';
      if (meter) meter.hidden = state === 'transcribing';
      mic.disabled = state === 'transcribing';
      if (state !== 'holding') view.drag(0, 0);
      syncAction();
    },
    level: level => meter?.style.setProperty('--level', String(Math.max(0, Math.min(1, level)))),
    drag: (cancel, lock) => { bar.style.setProperty('--cancel', String(cancel)); bar.style.setProperty('--lock', String(lock)); },
    hint: text => note(text),
    // A STARTING failure (the model was still loading at the press) makes the button follow the model, as the capability does.
    error: (text, code) => { note(text); if (code === 'STARTING') { speechStarting = true; paintAvailability(); } },
    announce: text => { if (live) live.textContent = text; },
    insert(text) {
      if (sendsAtOnce()) { sendTranscript(text); return; }
      const result = insertTranscript(input.value, input.selectionStart, input.selectionEnd, text);
      input.value = result.value;
      input.setSelectionRange?.(result.caret, result.caret);
      input.dispatchEvent(new Event('input', { bubbles: true })); // grows the box, saves the draft, switches the button to Send
      if (!globalThis.matchMedia?.('(pointer: coarse)').matches) input.focus?.();
      if (live) live.textContent = 'Transcript added to your message. Review it and send.';
    },
  };
  // Voice message sent at once: any typed text is kept and the transcript is appended after it; Send's own path submits the box.
  // A transcript only reaches here after a completed transcription (never a cancel, an empty result or a failure).
  const sendTranscript = text => {
    const typed = input.value.trim();
    input.value = typed ? `${typed} ${text}` : text;
    input.dispatchEvent(new Event('input', { bubbles: true }));
    if (live) live.textContent = 'Voice message sent.';
    composer.requestSubmit?.();
  };
  const controller = createDictation({
    transport, view, language, session,
    onStart: () => speech.cancel(), // the microphone and a reading never overlap
    blocked: () => handsfreeOn ? HANDSFREE_BUSY : (speechReason || ''),
  });

  const isStarting = () => transport.starting?.() === true || speechStarting;
  // STARTING is transient: while it lasts the page asks again (phone: dictation.query; LAN: /api/capabilities), bounded.
  const stopFollowingStarting = () => { clearTimer(startingTimer); startingTimer = null; startingTries = 0; };
  const followStarting = () => {
    if (!mounted || !isStarting()) { stopFollowingStarting(); return; }
    if (startingTimer || startingTries >= STARTING_RETRY_LIMIT) return;
    startingTries += 1;
    startingTimer = setTimer(() => { startingTimer = null; void refresh(); }, STARTING_RETRY_MS); // refresh asks the phone too
  };
  const paintAvailability = () => {
    const availability = transport.availability(), reason = !availability.ok ? availability.reason : speechReason;
    mic.setAttribute('aria-disabled', String(!!reason));
    mic.dataset.speech = isStarting() ? 'starting' : '';
    mic.title = reason || 'Hold to dictate';
    followStarting();
  };
  // Runs at start and on every 'nodellm:updated' (the Models page dispatches it after Use/Stop). The phone's capability is asked
  // again as well: it is a cheap local message and its answer repaints the button through transport.onChange.
  const refresh = async () => {
    transport.query?.();
    if (!connected()) return;
    try {
      const caps = await api.sessionClient()('/api/capabilities');
      if (!mounted) return;
      const speech = caps.speechToText;
      speechReason = speech?.available === false ? speechUnavailableText({ code: speech.code, text: speech.reason }) : '';
      speechStarting = speech?.available === false && speech.code === 'STARTING';
    } catch { /* the node answers again at the next update; the press itself still reports a node error */ }
    speechLanguage.load().catch(() => {});
    voiceSend.load().catch(() => {});
    paintAvailability();
  };

  const signedIn = () => { if (connected()) return true; openLogin(); return false; };
  const onDown = event => {
    if (!gesture(event)) return;
    if (event.button > 0 || !event.isPrimary) return;
    // Decided from the live text at press time, never from a cached role: with text this press is Send's, not a dictation.
    if (!micPressEngages(input.value)) { syncAction(); return; }
    if (!signedIn()) return;
    // The phone may have become ready since the last answer: a press while unavailable asks again (cheap, no recording starts).
    if (!transport.availability().ok) transport.query?.();
    // A press while the model loads asks now and restarts the bounded wait, so the button follows the model without another press.
    if (isStarting()) { stopFollowingStarting(); void refresh(); }
    event.preventDefault(); note('');
    if (controller.press(event.clientX, event.clientY)) mic.setPointerCapture?.(event.pointerId);
  };
  const onMove = event => controller.move(event.clientX, event.clientY);
  const onUp = () => controller.release();
  const onInterrupted = () => controller.interrupt();
  const onKeyDown = event => {
    if (event.key !== ' ' && event.key !== 'Enter') return;
    if (!gesture(event)) return;
    event.preventDefault();
    if (!event.repeat && signedIn()) { note(''); controller.toggleLocked(); }
  };
  const onKeyUp = event => { if (event.key === ' ') event.preventDefault(); }; // Space would click on key up
  const onEscape = event => { if (event.key === 'Escape' && controller.state() !== 'idle') { event.preventDefault(); controller.discard(); } };
  const onHidden = () => { if (root.visibilityState === 'hidden') controller.discard(); };
  const noMenu = event => event.preventDefault(); // a long press on touch screens opens the context menu
  // Tapping Send must not move focus: a blur closes the keyboard, the nav bar returns under the finger and the click is lost.
  // Only the focus change is cancelled (mousedown); the click still submits.
  const keepFocusOnSend = event => event.preventDefault();
  // Repaint the round button from the live text whenever the draft changes, including the IME's composition end.
  const repaint = () => syncAction();
  // Hands-free and dictation share the microphone: starting hands-free during a dictation is refused.
  const guardHandsfree = event => {
    if (controller.state() === 'idle' || !event.target?.closest?.('#handsfree-toggle')) return;
    event.stopPropagation(); event.preventDefault(); note(DICTATION_BUSY);
  };

  mic.addEventListener('pointerdown', onDown);
  mic.addEventListener('pointermove', onMove);
  mic.addEventListener('pointerup', onUp);
  mic.addEventListener('pointercancel', onInterrupted);
  mic.addEventListener('lostpointercapture', onInterrupted);
  mic.addEventListener('keydown', onKeyDown);
  mic.addEventListener('keyup', onKeyUp);
  mic.addEventListener('contextmenu', noMenu);
  trash?.addEventListener('click', () => controller.discard());
  done?.addEventListener('click', () => controller.done());
  root.addEventListener('keydown', onEscape);
  root.addEventListener('visibilitychange', onHidden);
  root.addEventListener('click', guardHandsfree, true);
  send?.addEventListener('mousedown', keepFocusOnSend);
  input.addEventListener('compositionend', repaint);
  input.addEventListener('change', repaint);
  globalThis.addEventListener?.('nodellm:updated', refresh);
  const unchanged = transport.onChange?.(paintAvailability);
  view.render({ state: 'idle', elapsedMs: 0 });
  paintAvailability();
  void refresh();
  return () => {
    mounted = false; clearNoteTimer(noteTimer); stopFollowingStarting(); controller.dispose(); unchanged?.(); transport.dispose?.();
    root.removeEventListener('keydown', onEscape); root.removeEventListener('visibilitychange', onHidden); root.removeEventListener('click', guardHandsfree, true); root.removeEventListener?.('handsfree-change', onHandsfreeChange);
    send?.removeEventListener('mousedown', keepFocusOnSend); input.removeEventListener('compositionend', repaint); input.removeEventListener('change', repaint);
    globalThis.removeEventListener?.('nodellm:updated', refresh);
  };
}

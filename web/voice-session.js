// Hands-free state machine (pure). One reducer serves both transports:
//  - browser: the page captures, segments and sends each utterance as one turn (tickets tag every turn and speech);
//  - app: the app captures, segments and speaks natively; the page only shows the app's state and voice events.
// dispatch(event) returns the effects the controller must run; the reducer performs no I/O.
// Order is fixed by the owner contract: STT first, the answer only after the transcript, speech only after the answer.

// State names are the phone's (docs/speech.md, state machine): idle, listening, transcribing, answering, speaking, waiting, error.
// 'waiting' is shown in both transports while the run waits for the person on screen; the turn state under it is kept.
export const STATES = Object.freeze({ IDLE: 'idle', LISTENING: 'listening', TRANSCRIBING: 'transcribing', ANSWERING: 'answering', SPEAKING: 'speaking', WAITING: 'waiting', ERROR: 'error' });
const APP_STATES = new Set(Object.values(STATES));
const APP_ENDING = new Set(['idle', 'error']);
const level = value => Math.max(0, Math.min(1, Number(value) || 0));
/** Spoken once when the run waits for the master's approval on the screen. Approval is never given by voice. */
export const APPROVAL_SENTENCE = 'I need your approval on the screen.';

export function createVoiceSession() {
  let mode = null;   // 'browser' | 'app' | null when stopped
  let turn = null;   // ticket of the turn in progress (browser), or null
  let speech = null; // ticket whose speech is running (browser), or null
  let streamClosed = null; // ticket whose sentence stream ended or failed: one stream per turn, so its later sentences are not read and its final speak event never re-reads the answer
  let streaming = null; // ticket whose answer is being read sentence by sentence while the model still writes it (browser), or null
  let snapshot = { active: false, state: STATES.IDLE, level: 0, transcript: '', notice: '', waiting: null };
  let turnState = STATES.IDLE; // the state under a wait: what the machine shows again on resume
  let waitingId = null;      // the tool run the person must answer on screen
  const spokenWaits = new Set(); // waits whose notice was already spoken (once per run)
  const listeners = new Set();
  // The shown state is 'waiting' while a wait is set (either transport), otherwise the last turn state.
  const publish = patch => {
    if (patch.state !== undefined) turnState = patch.state;
    snapshot = { ...snapshot, ...patch, state: (patch.waiting !== undefined ? patch.waiting : snapshot.waiting) ? STATES.WAITING : turnState };
    for (const listener of listeners) listener(snapshot);
  };
  const stopTurn = () => { const ticket = turn; turn = null; return ticket; };
  const settle = () => { if (speech === null) publish({ state: STATES.LISTENING }); };

  const reducers = {
    begin(event) {
      mode = event.mode; turn = null; speech = null; streaming = null; streamClosed = null;
      waitingId = null; spokenWaits.clear();
      publish({ active: true, state: STATES.LISTENING, level: 0, transcript: '', notice: '', waiting: null });
    },
    end(event, effects) {
      if (mode === 'browser' && turn !== null) effects.push({ type: 'cancel-turn', ticket: stopTurn() });
      if (mode === 'browser' && speech !== null) { speech = null; streaming = null; effects.push({ type: 'cancel-speech' }); }
      if (mode === 'browser') effects.push({ type: 'release-mic' });
      if (mode === 'app') effects.push({ type: 'stop-app' });
      mode = null;
      waitingId = null;
      publish({ active: false, state: STATES.IDLE, level: 0, notice: event.notice ?? snapshot.notice, waiting: null });
    },
    fatal(event, effects) { reducers.end({ notice: event.message }, effects); },
    level(event) { publish({ level: level(event.level) }); },
    'speech-confirmed'(event, effects) {
      // While the person must answer on screen, speech is not a turn and never cancels the run (approval is not by voice).
      if (mode !== 'browser' || snapshot.waiting) return;
      // Only confirmed speech (400 ms voiced, voice-vad.js) stops the voice: a bare speech start may be a blip that is dropped afterwards. It never
      // cancels a turn in flight by itself: a complete, substantial utterance replaces it (utterance). The controller only reports this event while
      // the voice speaks when barge-in is safe (echo cancellation).
      if (speech === null) return;
      speech = null; streaming = null; effects.push({ type: 'cancel-speech' });
      // The model may still be writing the answer that was being read: stopping the voice stops the run too.
      if (turn !== null) effects.push({ type: 'cancel-turn', ticket: stopTurn() });
      publish({ state: STATES.LISTENING, notice: '' });
    },
    utterance(event, effects) {
      if (mode !== 'browser') return;
      if (snapshot.waiting) { publish({ notice: 'Answer on the screen first.' }); return; }
      if (turn !== null) effects.push({ type: 'cancel-turn', ticket: stopTurn() }); // the controller only sends a substantial utterance here
      turn = event.ticket;
      publish({ state: STATES.TRANSCRIBING, notice: '' });
      effects.push({ type: 'start-turn', ticket: event.ticket, file: event.file, language: event.language, request: event.request });
    },
    voice(event, effects) {
      if (mode === null) return;
      // Browser turns are tagged: an event of a cancelled or older turn is stale and ignored. The app's events carry no ticket.
      if (mode === 'browser' && event.ticket !== turn) return;
      const data = event.data ?? {};
      switch (event.event) {
        case 'transcribing':
          if (mode === 'browser') publish({ state: STATES.TRANSCRIBING });
          break;
        case 'transcript':
          publish({ transcript: String(data.text ?? ''), state: mode === 'browser' ? STATES.TRANSCRIBING : turnState });
          effects.push({ type: 'append-user', text: String(data.text ?? '') });
          break;
        case 'answering':
          if (mode === 'browser') publish({ state: STATES.ANSWERING });
          // The chat's own follower renders the run (tool cards, approval and question cards); the page keeps no copy.
          if (data.run) effects.push({ type: 'attach-run', run: String(data.run) });
          break;
        case 'answer':
          effects.push({ type: 'append-answer', text: String(data.text ?? ''), run: data.run ?? null });
          break;
        case 'sentence':
          // A completed sentence of the answer the model is still writing: read at once (the first one starts the speech; later ones queue behind it).
          if (mode === 'browser' && streamClosed !== event.ticket && String(data.text ?? '').trim()) {
            if (speech === null) { speech = event.ticket; streaming = event.ticket; publish({ state: STATES.SPEAKING }); }
            if (streaming === event.ticket) effects.push({ type: 'speak-sentence', ticket: event.ticket, text: String(data.text), language: String(data.language ?? ''),
              ...(data.audio === 'node' ? { audio: 'node', voice: typeof data.voice === 'string' ? data.voice : '', speed: Number(data.speed) } : {}) });
          }
          break;
        case 'speak':
          // Speech is only ever started by the browser; in the app the native engine speaks and reports its state.
          // `streamed: true` is final: the sentences were announced (the text only repeats them), so the answer is never read whole again, even when the stream
          // already ended or failed (a failed voice must not make the earlier part repeat). Only an answer that was never announced as sentences is read from `text`.
          if (mode === 'browser' && data.streamed === true) {
            if (streaming === event.ticket) effects.push({ type: 'speak-finish', ticket: event.ticket }); // the end of the stream is all that is left
          } else if (mode === 'browser' && streamClosed !== event.ticket && streaming !== event.ticket) {
            speech = event.ticket;
            publish({ state: STATES.SPEAKING });
            effects.push({ type: 'speak', ticket: event.ticket, text: String(data.text ?? ''), language: String(data.language ?? ''),
              ...(data.audio === 'node' ? { audio: 'node', voice: typeof data.voice === 'string' ? data.voice : '', speed: Number(data.speed) } : {}) });
          }
          break;
        case 'done':
          if (mode === 'browser') { stopTurn(); settle(); }
          break;
        case 'cancelled':
          if (mode === 'browser') { stopTurn(); settle(); }
          break;
        case 'failed': {
          if (mode === 'browser' && streaming === event.ticket) { speech = null; streaming = null; streamClosed = event.ticket; effects.push({ type: 'cancel-speech' }); } // the answer was cut: what is queued is not read on
          if (mode === 'browser') stopTurn();
          const stage = data.stage ? `${data.stage} ` : '';
          // A fragment with no recognisable speech is normal in a loop that listens all the time: not an error to show.
          if (data.code !== 'NO_SPEECH') publish({ notice: `Hands-free ${stage}failed: ${data.message ?? 'the turn stopped.'}` });
          if (mode === 'browser') settle();
          break;
        }
        default:
          break;
      }
    },
    'speech-end'(event) {
      if (speech === null || event.ticket !== speech) return; // a cancelled speech reports its end too: ignored
      if (streaming === event.ticket) streamClosed = event.ticket; // ended or failed: this turn never opens another stream
      speech = null; streaming = null;
      if (event.failed) publish({ notice: event.reason || 'The speech service did not accept the answer.' });
      if (turn === null) publish({ state: STATES.LISTENING });
    },
    /**
     * The run waits for the person on screen (approval or question) or no longer does. The notice is spoken once per run, in
     * both transports: the page speaks it itself (browser) or through the app's speech port (app). The controller decides which.
     */
    waiting(event, effects) {
      if (mode === null) return;
      // The app is told once per wait (handsfree.wait with the reason) and once when it ends (handsfree.resume); a change of reason is sent again.
      if (!event.kind) {
        if (snapshot.waiting) {
          waitingId = null; publish({ waiting: null });
          if (mode === 'app') effects.push({ type: 'app-resume' });
        }
        return;
      }
      if (event.id !== waitingId || event.kind !== snapshot.waiting) {
        waitingId = event.id; publish({ waiting: event.kind, notice: '' });
        if (mode === 'app') effects.push({ type: 'app-wait', reason: event.kind });
      }
      if (event.text && !spokenWaits.has(event.id)) {
        spokenWaits.add(event.id);
        effects.push({ type: 'speak-notice', text: String(event.text) });
      }
    },
    'app-state'(event) {
      if (mode !== 'app') return;
      const state = APP_STATES.has(event.state) ? event.state : STATES.LISTENING;
      const patch = { state, level: event.level !== undefined ? level(event.level) : snapshot.level };
      if (event.message) patch.notice = String(event.message);
      // The app ends its session with idle or error: the page's session ends with it.
      if (APP_ENDING.has(state)) { mode = null; patch.active = false; patch.level = 0; patch.waiting = null; waitingId = null; }
      publish(patch);
    },
  };

  return {
    /** Applies one event and returns the effects to run, in order. Unknown events are ignored. */
    dispatch(event) {
      const effects = [];
      reducers[event.type]?.(event, effects);
      return effects;
    },
    mode: () => mode,
    turn: () => turn,
    snapshot: () => snapshot,
    subscribe(listener) { listeners.add(listener); listener(snapshot); return () => listeners.delete(listener); },
  };
}

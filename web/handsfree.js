// Hands-free controller: connects the state machine (voice-session.js) to one transport: the browser (capture, VAD, turn
// runner, speech output) or the app (voice port, which captures, segments and speaks natively). It owns the lifecycle:
// start, stop, release of the microphone, and a generation check so that nothing started before a stop applies after it.
// Turns and speech carry tickets, so a late event of a cancelled turn is dropped by the machine. The chat only receives
// final messages through `sink`: {user(text), answer(text, run)}.
import { createVoiceSession, APPROVAL_SENTENCE } from './voice-session.js';
import { encodeWav, joinSamples } from './voice-audio.js';
import { levelOfDb } from './voice-vad.js';

export const MICROPHONE_SILENT_MESSAGE = "The microphone returned only digital silence. It may be turned off in the device's privacy settings.";
import { speakableText, splitSentences, detectLanguage } from './speech-text.js';
import { planChunks } from './speech-sentences.js';
import { NO_VOICE_MESSAGE } from './node-voice.js';
import { speech } from './speech-reader.js';
import { speechSession } from './speech-session.js';

/**
 * Dependencies (all injectable):
 *  startCapture({onSamples}) -> Promise<{stop()}>      browser microphone (voice-capture.js)
 *  warm() -> void                                      optional: asks the node to ready its speech engine (browser capture only; the app warms its own)
 *  createDetector() -> {push(samples)}                   voice activity detector (voice-vad.js)
 *  makeTurns(deliver) -> {start, cancel}                 turn runner (voice-turns.js), deliver(ticket, event, data)
 *  output({prefer}) -> speech output {speak, cancel}     speech-output.js currentOutput(); prefer 'node' when the turn's speak event says audio: "node"
 *  port {available, send, subscribe}                     app voice port (voice-port.js)
 *  request() -> object                                   conversation options of the chat, read at each utterance
 *  readQuestion(id) -> {question, choices}              the options of a question card, read aloud (no answer by voice)
 */
export const MAXIMUM_TURN_MILLISECONDS = 60000; // split parts of one speech join into one turn, up to this length
// The same numbers as the phone's HandsFreeSession: a blip never reaches the STT; replacing a turn in flight needs real speech.
export const MINIMUM_VOICED_MILLISECONDS = 400;
export const REPLACE_VOICED_MILLISECONDS = 600;
export const ECHO_TAIL_SAMPLES = 4800; // 300 ms of capture ignored after the voice really stopped playing

export function createHandsfree({ startCapture, warm = () => {}, createDetector, makeTurns, output, port, sink, request = () => ({}), readQuestion = async () => ({ question: '', choices: [] }), language = null }) {
  // The speech language is read at each use: a preference saved in Profile applies to the next turn or start.
  const languageOf = () => (typeof language === 'function' ? language() : language) || null;
  const session = createVoiceSession();
  let runSession = '';
  const turns = makeTurns((ticket, event, data) => apply({ type: 'voice', ticket, event, data }));
  let transport = null, generation = 0, ticketCounter = 0, microphone = null, detector = null;
  let parts = [], partsMilliseconds = 0, partsVoiced = 0; // split parts of the speech in progress
  let bargeIn = false, deafSamples = 0; // half-duplex unless the microphone track reports echo cancellation; the tail after the voice ends
  let streamRun = null; // the answer being read while the model writes it: {ticket, speaker, pending, finished, options, lang}
  let noticeSpeaking = false; // a wait notice (no ticket, so the state machine never tracks it) is being spoken: Stop must silence it too
  let speaking = null; // the output that speaks the answer now (node voice, phone or browser): barge-in and stop cancel this one

  port.subscribe(message => {
    if (transport !== 'app') return;
    if (message.type === 'handsfree.state') {
      apply({ type: 'app-state', state: message.state, level: message.level, message: message.message });
      if (!session.snapshot().active) transport = null; // the app ended its session
    } else if (message.type === 'voice.event') apply({ type: 'voice', event: message.event, data: message.data });
    else if (message.type === 'handsfree.level' && Number.isFinite(message.dbfs)) apply({ type: 'level', level: levelOfDb(message.dbfs) });
  });

  function apply(event) { run(session.dispatch(event)); }

  function run(effects) {
    for (const effect of effects) {
      switch (effect.type) {
        case 'start-turn':
          turns.start({ ticket: effect.ticket, file: effect.file, language: effect.language, request: effect.request, session: runSession }).catch(() => {});
          break;
        case 'cancel-turn': turns.cancel(effect.ticket); break;
        case 'speak': speak(effect); break;
        case 'speak-sentence': speakSentence(effect); break;
        case 'speak-finish': finishSentences(effect.ticket); break;
        case 'cancel-speech': (speaking ?? output()).cancel(); speaking = null; streamRun = null; break;
        case 'append-user': sink.user(effect.text); break;
        case 'append-answer': sink.answer(effect.text, effect.run); break;
        case 'attach-run': sink.attach?.(effect.run); break;
        case 'speak-notice': speakNotice(effect.text); break;
        case 'release-mic': microphone?.stop(); microphone = null; break;
        case 'stop-app': port.send({ type: 'handsfree.stop' }); break;
        case 'app-wait': port.send({ type: 'handsfree.wait', reason: effect.reason }); break;
        case 'app-resume': port.send({ type: 'handsfree.resume' }); break;
        default: break;
      }
    }
  }

  /**
   * A wait notice (approval sentence, question with options). In the app it is spoken only through the app's speech adapter:
   * without the app speech port it is shown only, never read by the browser on the phone. Speech of a notice has no ticket,
   * so its end and failure never change the state machine.
   */
  function speakNotice(text) {
    if (transport === 'app' && output().kind !== 'app') return;
    noticeSpeaking = true;
    speak({ ticket: null, text, language: '' });
  }

  /** Speaks the answer sentence by sentence; speech-end comes after the last sentence, and a refused sentence stops the speech. */
  function speak(effect) {
    const gen = generation, ticket = effect.ticket;
    const end = (failed, reason) => {
      if (gen !== generation) return;
      if (ticket === null) noticeSpeaking = false;
      if (session.snapshot().state === 'speaking') deafSamples = ECHO_TAIL_SAMPLES; // it ended by itself (not by barge-in): the room still rings
      apply({ type: 'speech-end', ticket, failed, reason });
    };
    const sentences = planChunks(splitSentences(speakableText(effect.text)));
    if (!sentences.length) { end(false); return; }
    const lang = effect.language || detectLanguage(effect.text);
    const node = effect.audio === 'node';
    const speaker = output({ prefer: node ? 'node' : '' });
    speaking = speaker;
    if (speaker.isAvailable?.() === false && !node) { end(true, NO_VOICE_MESSAGE); return; }
    // Node voice: the voice and speed the node announced; the sentences are fetched one after the other (node-voice.js).
    const options = node ? { voice: effect.voice || undefined, speed: Number.isFinite(effect.speed) ? effect.speed : undefined } : undefined;
    sentences.forEach((sentence, index) => {
      const last = index === sentences.length - 1;
      Promise.resolve(speaker.speak(sentence, lang, last ? () => { const problem = speaker.takeProblem?.(); end(!!problem, problem || undefined); } : undefined, options))
        .then(accepted => { if (!accepted) { speaker.cancel(); end(true); } }, () => end(true));
    });
  }

  /**
   * A completed sentence of the answer the node is still writing: queued behind the earlier ones on the same voice (one-ahead synthesis happens in the voice).
   * The speech ends only once the node says the stream is finished and every sentence played; a refused sentence ends it at once with the reason.
   */
  function speakSentence(effect) {
    const gen = generation;
    if (!streamRun || streamRun.ticket !== effect.ticket) {
      const node = effect.audio === 'node';
      const speaker = output({ prefer: node ? 'node' : '' });
      streamRun = { ticket: effect.ticket, gen, speaker, pending: 0, finished: false, ended: false,
        options: node ? { voice: effect.voice || undefined, speed: Number.isFinite(effect.speed) ? effect.speed : undefined } : undefined };
      speaking = speaker;
      if (speaker.isAvailable?.() === false && !node) { endStream(streamRun, true, NO_VOICE_MESSAGE); return; }
    }
    const run = streamRun;
    if (run.ended) return;
    const lang = effect.language || detectLanguage(effect.text);
    for (const sentence of splitSentences(speakableText(effect.text))) {
      run.pending++;
      Promise.resolve(run.speaker.speak(sentence, lang, () => { run.pending--; maybeEnd(run); }, run.options))
        .then(accepted => { if (!accepted && !run.ended) { run.speaker.cancel(); endStream(run, true); } }, () => endStream(run, true));
    }
  }

  function finishSentences(ticket) {
    if (!streamRun || streamRun.ticket !== ticket) return;
    streamRun.finished = true;
    maybeEnd(streamRun);
  }

  function maybeEnd(run) { if (run.finished && run.pending <= 0) { const problem = run.speaker.takeProblem?.(); endStream(run, !!problem, problem || undefined); } }

  function endStream(run, failed, reason) {
    if (run.ended || run.gen !== generation) return;
    run.ended = true;
    if (streamRun === run) streamRun = null;
    if (!failed && session.snapshot().state === 'speaking') deafSamples = ECHO_TAIL_SAMPLES; // it ended by itself: the room still rings
    apply({ type: 'speech-end', ticket: run.ticket, failed, reason });
  }

  /** True while the capture must not feed the detector: the voice speaks without verified echo cancellation, or it just stopped. */
  function deaf(count) {
    if (session.snapshot().state === 'speaking' && !bargeIn) return true;
    if (deafSamples <= 0) return false;
    deafSamples -= count;
    return true;
  }

  function sendTurn(samples) {
    const ticket = ++ticketCounter;
    const file = new Blob([encodeWav(samples)], { type: 'audio/wav' });
    apply({ type: 'utterance', ticket, file, language: languageOf(), request: request() });
  }

  function onSamples(samples, gen) {
    if (gen !== generation || !detector) return;
    if (deaf(samples.length)) { detector.discardPending?.(); parts = []; partsMilliseconds = 0; partsVoiced = 0; return; } // half-duplex: the page's own voice is never an utterance
    for (const event of detector.push(samples)) {
      if (event.type === 'utterance') {
        parts.push(event.samples);
        partsMilliseconds += event.durationMs;
        partsVoiced += event.voicedMs ?? event.durationMs;
        // A split part continues the same speech: it waits for the rest unless the turn is already at its maximum length.
        if (!event.split || partsMilliseconds >= MAXIMUM_TURN_MILLISECONDS) {
          const joined = parts.length === 1 ? parts[0] : joinSamples(parts);
          const voiced = partsVoiced;
          parts = []; partsMilliseconds = 0; partsVoiced = 0;
          const inFlight = session.turn() !== null;
          if (voiced >= (inFlight ? REPLACE_VOICED_MILLISECONDS : MINIMUM_VOICED_MILLISECONDS)) sendTurn(joined); // otherwise a blip: the turn in flight, if any, goes on
        }
      } else if (event.type === 'microphone-silent') {
        stopAll(MICROPHONE_SILENT_MESSAGE);
        return;
      } else if (event.type === 'level' || event.type === 'speech-confirmed') {
        apply(event);
      }
    }
  }

  let questionAsked = null;
  let observedWait = null; // the wait of the run the chat follows, kept across a stop so a new app session can be told again
  /** Reads a run the chat follows: an approval or a question on screen is announced; the page never answers it by voice. */
  function observeRun(run) {
    observedWait = run.state === 'WAITING_APPROVAL' && run.activeTool ? { kind: 'approval', id: run.activeTool }
      : run.state === 'WAITING_USER' && run.activeTool ? { kind: 'question', id: run.activeTool } : null;
    if (run.state === 'WAITING_APPROVAL' && run.activeTool) {
      apply({ type: 'waiting', kind: 'approval', id: run.activeTool, text: APPROVAL_SENTENCE });
    } else if (run.state === 'WAITING_USER' && run.activeTool) {
      const id = run.activeTool;
      apply({ type: 'waiting', kind: 'question', id });
      if (questionAsked === id) return;
      questionAsked = id;
      readQuestion(id)
        .then(({ question, choices }) => {
          const options = choices.map((choice, index) => `Option ${index + 1}: ${choice}.`).join(' ');
          const asked = question.trim();
          apply({ type: 'waiting', kind: 'question', id, text: `Question: ${asked}${/[.?!]$/.test(asked) ? '' : '.'} ${options}` });
        })
        .catch(() => {});
    } else {
      apply({ type: 'waiting', kind: null });
    }
  }

  /**
   * Forgets the wait the controller holds for the run the chat followed: a chat switch, a sign-out or another run being followed.
   * The run is no longer observed, so its wait cannot be shown again; in the app the wait ends with handsfree.resume.
   */
  function forgetRun() {
    observedWait = null; questionAsked = null;
    apply({ type: 'waiting', kind: null });
  }

  function stopAll(notice) {
    generation++; streamRun = null;
    if (noticeSpeaking) { (speaking ?? output()).cancel(); speaking = null; noticeSpeaking = false; } // the state machine cancels the answer's speech, never a notice's
    detector = null;
    parts = []; partsMilliseconds = 0; partsVoiced = 0; bargeIn = false; deafSamples = 0;
    transport = null;
    run(session.dispatch({ type: 'end', notice }));
  }

  return {
    async start() {
      if (transport) return;
      speech.cancel(); // a read-aloud and the live voice never overlap
      const gen = ++generation;
      if (port.available()) {
        transport = 'app';
        try {
          apply({ type: 'begin', mode: 'app' });
          const code = languageOf();
          port.send({ type: 'handsfree.start', ...(code ? { language: code } : {}), request: request() });
          // The run may still wait for the person: the app must know before it hears any speech.
          if (observedWait) apply({ type: 'waiting', kind: observedWait.kind, id: observedWait.id });
        } catch (error) { stopAll(error.message); } // never leave the transport set without a running session
        return;
      }
      transport = 'browser';
      try {
        runSession = speechSession.renew(); // a new run: the node detects the language again on its first long utterance
        detector = createDetector();
        parts = []; partsMilliseconds = 0; partsVoiced = 0; bargeIn = false; deafSamples = 0; // no split part is carried into a new listening run
        apply({ type: 'begin', mode: 'browser' });
        if (observedWait) apply({ type: 'waiting', kind: observedWait.kind, id: observedWait.id });
      } catch (error) { stopAll(error.message); return; }
      try { warm(); } catch { /* a hint only */ }
      try {
        const started = await startCapture({ onSamples: samples => onSamples(samples, gen) });
        if (gen !== generation) { started.stop(); return; }
        microphone = started;
        bargeIn = started.echoCancellation === true;
      } catch (error) {
        if (gen === generation) stopAll(error.message);
      }
    },
    /** Stops at once: cancels the running turn and speech, releases the microphone, tells the app to stop. */
    stop(notice) { if (transport) stopAll(notice); },
    active: () => transport !== null,
    snapshot: () => session.snapshot(),
    subscribe: listener => session.subscribe(listener),
    observeRun,
    forgetRun,
  };
}

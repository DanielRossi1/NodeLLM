// Dictation controller: runs the gesture machine's effects against one transport. No DOM: the page gives it a `view`.
//   view.render({state, elapsedMs})   state changed or a second passed
//   view.level(0..1)                  microphone level while recording
//   view.drag(cancel, lock)           slide progress 0..1 while held
//   view.hint(text) / view.error(text) / view.announce(text) / view.insert(text) (a transcript, to the box or sent)
// The transcript only ever goes to view.insert; the page decides whether that inserts it or sends it (dictation-ui.js).
import { createDictationMachine, DICTATION_LIMITS, recordingCap } from './dictation-machine.js';
import { DictationError } from './dictation-errors.js';

const SPOKEN = Object.freeze({ holding: 'Recording', locked: 'Recording locked. Use done to transcribe or delete to cancel.', transcribing: 'Transcribing' });

/**
 * blocked() -> string: a reason dictation must not start now (hands-free uses the microphone), '' when free.
 * language() -> string: the speech language preference ('' automatic).
 * session() -> string: the id of this page's dictation conversation (speech-session.js), sent so the node keeps one detected language.
 */
export function createDictation({ transport, view, onStart = () => {}, language = () => '', session = () => '', blocked = () => '', now = () => Date.now(), setTick = setInterval, clearTick = clearInterval, limits = {} }) {
  const machine = createDictationMachine(limits);
  const pageCapMs = limits.maxRecordingMs ?? DICTATION_LIMITS.maxRecordingMs;
  let generation = 0, started = Promise.resolve(false), tick = null, lastState = 'idle';

  const paint = () => {
    const state = machine.state();
    view.render({ state, elapsedMs: machine.elapsed(now()) });
    if (state !== lastState) { if (SPOKEN[state]) view.announce(SPOKEN[state]); lastState = state; }
    const recording = state === 'holding' || state === 'locked';
    if (recording && !tick) tick = setTick(() => { run(machine.tick(now(), recordingCap(pageCapMs, transport.maxRecordingMs?.()))); paint(); }, 250);
    if (!recording && tick) { clearTick(tick); tick = null; }
  };

  function run(effects) {
    for (const effect of effects) {
      switch (effect.type) {
        case 'start': {
          const mine = ++generation;
          started = transport.start({ language: language() || '', session: session() }).then(() => mine === generation, error => { if (mine === generation) run(machine.failed(error)); return false; });
          break;
        }
        case 'cancel': {
          // The late cancel only runs while no newer recording began: a new start bumps the generation and owns the transport.
          const mine = ++generation, previous = started;
          previous.then(() => { if (mine === generation) transport.cancel(); });
          view.announce('Recording cancelled');
          break;
        }
        case 'stop': {
          const mine = generation, pending = started;
          pending.then(ok => ok ? transport.stop() : null).then(
            text => { if (text !== null && mine === generation) { run(machine.transcript(text)); paint(); } },
            error => { if (mine === generation) { run(machine.transcriptionFailed(error)); paint(); } });
          break;
        }
        case 'insert': view.insert(effect.text); break;
        case 'hint': view.hint(effect.text); break;
        case 'error': view.error(effect.error instanceof DictationError ? effect.error.message : effect.error?.message || 'Dictation failed.', effect.error?.code); break;
        case 'drag': view.drag(effect.cancel, effect.lock); break;
        case 'capped': view.announce('Maximum recording length reached. Transcribing.'); break;
        default: break;
      }
    }
  }

  const unsubscribeLevel = transport.onLevel(level => view.level(level));
  const unsubscribeFailure = transport.onFailure(error => { run(machine.failed(error)); transport.cancel(); paint(); });
  // The phone ended the recording at its own cap: transcribe what it sends, into the text box like any transcript.
  const unsubscribeAutoStop = transport.onAutoStop?.(() => { run(machine.phoneEnded()); paint(); }) ?? (() => {});

  /** Refuses a start when dictation is unavailable or blocked: the reason is shown, the machine stays idle. */
  const allowed = () => {
    if (machine.state() !== 'idle') return true; // later gesture steps are never blocked
    const busy = blocked();
    if (busy) { view.error(busy); return false; }
    const availability = transport.availability();
    if (!availability.ok) { view.error(availability.reason); return false; }
    return true;
  };

  return {
    state: machine.state,
    press(x, y) { if (!allowed()) return false; if (machine.state() === 'idle') onStart(); run(machine.press(now(), x, y)); paint(); return true; },
    move(x, y) { run(machine.move(x, y)); paint(); },
    release() { run(machine.release(now())); paint(); },
    interrupt() { run(machine.interrupt()); paint(); },
    toggleLocked() { if (!allowed()) return; if (machine.state() === 'idle') onStart(); run(machine.toggleLocked(now())); paint(); },
    done() { run(machine.done()); paint(); },
    discard() { run(machine.discard()); paint(); },
    dispose() { run(machine.discard()); if (tick) clearTick(tick); tick = null; unsubscribeLevel(); unsubscribeFailure(); unsubscribeAutoStop(); },
  };
}

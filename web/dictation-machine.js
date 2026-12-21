// Dictation gesture state machine: pure (no DOM, no timers, no audio). The page feeds it pointer, key and clock events with
// timestamps; it answers with the new state and a list of effects for the controller to run. WhatsApp-style gestures:
// hold to record, release to transcribe, slide left to cancel, slide up to lock, a very short press does nothing.
//
// States: idle, holding (recording under the finger), locked (recording without the finger), transcribing.
// Effects: {type:'start'} {type:'stop'} {type:'cancel'} (discard audio) {type:'insert', text} {type:'hint', text}
//          {type:'error', error} {type:'drag', cancel, lock} (0..1 progress of the two slides) {type:'capped'}.

import { DictationError } from './dictation-errors.js';

// maxRecordingMs matches the phone's own cap (DictationSession, 60 s): the page must never outlast the phone's auto-submit.
export const DICTATION_LIMITS = Object.freeze({ shortPressMs: 300, cancelDistance: 90, lockDistance: 70, maxRecordingMs: 60000 });
export const SHORT_PRESS_HINT = 'Hold to record, release to stop';

/** The effective cap: the page's cap, lowered by the phone's advertised limit when it sends a positive one. */
export function recordingCap(pageMs, phoneMs) {
  const phone = Number.isFinite(phoneMs) && phoneMs > 0 ? phoneMs : Infinity;
  return Math.min(pageMs, phone);
}

export function createDictationMachine(limits = {}) {
  const { shortPressMs, cancelDistance, lockDistance, maxRecordingMs } = { ...DICTATION_LIMITS, ...limits };
  let state = 'idle', startedAt = 0, originX = 0, originY = 0;
  const ratio = (value, limit) => Math.max(0, Math.min(1, value / limit));

  const beginRecording = (next, now) => { state = next; startedAt = now; };
  const end = effects => { state = 'idle'; return effects; };
  const autoStop = () => { state = 'transcribing'; return [{ type: 'drag', cancel: 0, lock: 0 }, { type: 'capped' }, { type: 'stop' }]; };

  return {
    state: () => state,
    elapsed: now => (state === 'holding' || state === 'locked' ? Math.max(0, now - startedAt) : 0),
    /** Pointer down on the microphone. Ignored unless idle. */
    press(now, x = 0, y = 0) {
      if (state !== 'idle') return [];
      originX = x; originY = y; beginRecording('holding', now);
      return [{ type: 'start' }];
    },
    /** Pointer moved while held: past the left threshold cancels, past the upward one locks. Left wins when both are crossed. */
    move(x, y) {
      if (state !== 'holding') return [];
      const left = originX - x, up = originY - y;
      if (left >= cancelDistance) return end([{ type: 'cancel' }, { type: 'drag', cancel: 0, lock: 0 }]);
      if (up >= lockDistance) { state = 'locked'; return [{ type: 'drag', cancel: 0, lock: 0 }]; }
      return [{ type: 'drag', cancel: ratio(left, cancelDistance), lock: ratio(up, lockDistance) }];
    },
    /** Pointer released: a short press records nothing; otherwise the audio is transcribed. */
    release(now) {
      if (state !== 'holding') return [];
      if (now - startedAt < shortPressMs) return end([{ type: 'cancel' }, { type: 'hint', text: SHORT_PRESS_HINT }]);
      state = 'transcribing';
      return [{ type: 'drag', cancel: 0, lock: 0 }, { type: 'stop' }];
    },
    /** The system took the pointer (call, scroll, lost capture): the held recording is discarded, never transcribed. */
    interrupt() {
      if (state !== 'holding') return [];
      return end([{ type: 'cancel' }, { type: 'drag', cancel: 0, lock: 0 }]);
    },
    /** Keyboard (Space or Enter on the microphone): starts a locked recording, or finishes it. */
    toggleLocked(now) {
      if (state === 'idle') { beginRecording('locked', now); return [{ type: 'start' }]; }
      if (state === 'locked') { state = 'transcribing'; return [{ type: 'stop' }]; }
      return [];
    },
    /** The check button of the recording bar. */
    done() { if (state !== 'locked') return []; state = 'transcribing'; return [{ type: 'stop' }]; },
    /** The trash button of the recording bar, or Escape. Also while transcribing: the wait is abandoned and the late transcript dropped. */
    discard() { if (state !== 'locked' && state !== 'holding' && state !== 'transcribing') return []; return end([{ type: 'cancel' }, { type: 'drag', cancel: 0, lock: 0 }]); },
    /** Clock: the recording stops by itself at the cap (capMs) and is transcribed. */
    tick(now, capMs = maxRecordingMs) {
      if ((state !== 'holding' && state !== 'locked') || now - startedAt < capMs) return [];
      return autoStop();
    },
    /** The phone ended the recording by itself (its own cap) and holds the transcript: the page transcribes at once. */
    phoneEnded() { if (state !== 'holding' && state !== 'locked') return []; return autoStop(); },
    /** The recording could not start or broke while recording. */
    failed(error) { if (state === 'idle') return []; return end([{ type: 'error', error }]); },
    /** The transcript arrived: it goes into the text box, never to the chat. */
    transcript(text) {
      if (state !== 'transcribing') return [];
      return end(String(text ?? '').trim() ? [{ type: 'insert', text: String(text).trim() }] : [{ type: 'error', error: new DictationError('NO_SPEECH') }]);
    },
    /** The transcription failed. */
    transcriptionFailed(error) { if (state !== 'transcribing') return []; return end([{ type: 'error', error }]); },
  };
}

/** Puts a transcript into a text value at the selection (end when none), with one space between it and its neighbours. */
export function insertTranscript(value, selectionStart, selectionEnd, text) {
  const length = value.length;
  const from = Math.min(selectionStart ?? length, length), to = Math.min(selectionEnd ?? from, length);
  const before = value.slice(0, from), after = value.slice(to);
  const lead = before && !/\s$/.test(before) ? ' ' : '';
  const trail = after && !/^\s/.test(after) ? ' ' : '';
  const inserted = `${lead}${text}${trail}`;
  const caret = before.length + lead.length + text.length + trail.length;
  return { value: before + inserted + after, caret };
}

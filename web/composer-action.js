// The composer's one round action button beside the text island. Its role follows the draft and the run:
//   generating -> stop, text present -> send, otherwise -> microphone (hidden when the page has no dictation control).
// While a dictation is recording the microphone keeps the slot (it holds the pointer), and a locked recording hides it
// because the recording bar has its own done and trash buttons.

/** @returns {'stop'|'send'|'mic'|'none'} the role to show; 'none' only while a locked recording or its transcription owns the bar. */
export function roleOf({ text = '', generating = false, dictation = 'idle', hasMic = true }) {
  if (dictation === 'locked') return 'none';
  if (dictation !== 'idle') return 'mic';
  if (generating) return 'stop';
  if (text.trim() || !hasMic) return 'send';
  return 'mic';
}

/** A press on the round button starts a dictation only while the draft is empty; with text the same button is Send. */
export const micPressEngages = (text = '') => !String(text).trim();

let generating = false;

/** Shows exactly one of the send, stop and microphone buttons. `next` is the run state when it changed (chat.js paint). */
export function sync(next, root = globalThis.document) {
  if (typeof next === 'boolean') generating = next;
  const find = selector => root?.querySelector?.(selector) ?? null;
  const send = find('#composer [type=submit]'), stop = find('#stop-generation'), mic = find('#dictate'), input = find('#prompt');
  const role = roleOf({ text: input?.value ?? '', generating, dictation: find('#composer')?.dataset?.dictation ?? 'idle', hasMic: !!mic });
  if (send) send.hidden = role !== 'send';
  if (stop) stop.hidden = role !== 'stop';
  if (mic) mic.hidden = role !== 'mic';
  return role;
}

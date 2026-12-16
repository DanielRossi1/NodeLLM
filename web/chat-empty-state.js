// Chat empty state copy. While an image model is loaded the chat says how to generate; otherwise the text-chat wording stays.
import * as imageGeneration from './image-generation.js';
import * as native from './native.js';
import { onUserReset } from './api.js';

const TEXT_NOTE = 'Load a model from the Models page to get started.';
const IMAGE_TITLE = 'Describe an image to generate it.';
const IMAGE_NOTE_MASTER = 'Open Options to set size, steps and CFG. Back to text chat is in the image dock.';
const IMAGE_NOTE_OWNER = 'Open Options to set size, steps and CFG. The node owner switches models to return to text chat.';
let runtimeReady = false;
/** Sign-out or another key: the node state of the previous user is no longer known; the note is repainted from the next snapshot. */
onUserReset(() => { runtimeReady = false; const note = document.querySelector('#chat-empty-note'); if (note) note.textContent = ''; });

/** Writes the heading and note of the empty chat; `ready` is the node's runtimeReady flag, remembered for later repaints. */
export function paintEmptyState(ready = runtimeReady) {
  runtimeReady = ready;
  const title = document.querySelector('#welcome h2'), note = document.querySelector('#chat-empty-note');
  if (!note) return;
  const image = imageGeneration.imageModel();
  if (title) title.textContent = image ? IMAGE_TITLE : 'How can I help?';
  note.textContent = image ? (native.available() ? IMAGE_NOTE_MASTER : IMAGE_NOTE_OWNER) : ready ? '' : TEXT_NOTE;
}

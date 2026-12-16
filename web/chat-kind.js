// Chat kinds: 'text' or 'image'. A chat keeps the kind it was created with; the node stores it on the chat record.
// Texts an image run leaves in its chat row when it settles without an image. The node keeps the same list (ImageNotes in
// gateway); tools/history_kind_paths_checks.mjs fails if the two lists differ.
export const IMAGE_NOTES = Object.freeze({
  interrupted: 'Image generation was interrupted.',
  stopped: 'Image generation was stopped.',
  noImage: 'Image generation finished without an image.',
  outOfMemory: 'Image generation ran out of memory. Try a smaller size.',
  failed: 'Image generation failed.',
  failedUnexpectedly: 'Image generation failed unexpectedly.',
});
export const FILTERS = ['all', 'text', 'image'];
export const LABELS = { all: 'All', text: 'Text', image: 'Images' };

/** Chats without a kind (older responses) are text chats. */
export const kindOf = chat => (chat?.kind === 'image' ? 'image' : 'text');

/** The saved drawer filter when it is valid; null means "use the default". */
export const validFilter = value => (FILTERS.includes(value) ? value : null);

/** Until the user picks a filter: the kind of the loaded model, otherwise everything. */
export const defaultFilter = ({ imageModel, textModel }) => (imageModel ? 'image' : textModel ? 'text' : 'all');

/** One line for the open chat when its kind does not match the loaded model; '' when it matches. */
export function mismatchBanner(kind, imageMode) {
  if (kind === 'image' && !imageMode) return 'This is an image chat. Load an image model to generate more.';
  if (kind !== 'image' && imageMode) return 'This is a text chat. Generating an image starts a new image chat.';
  return '';
}

/** Whether a stored message belongs to an image exchange: a pending image job, a generated image on an answer, or a settled note with its image marker. */
export const isImageRow = message => !!message?.imageJob
  || message?.type === 'assistant' && ((message.attachments?.length || 0) > 0 || (message.attachmentNotes?.length || 0) > 0)
  || message?.imageNote === true;

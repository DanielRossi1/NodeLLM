/** Kind of a library model: the Models filter and rows read it, never the file name. Pure: no DOM. */
export const KIND_FILTERS = ['all', 'text', 'image', 'speech', 'tts'];

/** 'projector' (vision projector), 'speech' (whisper.cpp ggml model), 'image' (diffusion) or 'text' (chat model). */
export function modelKind(model) {
  const descriptor = model?.descriptor || {};
  if (descriptor.architecture === 'clip') return 'projector';
  if (descriptor.speech) return 'speech';
  if (descriptor.imageFamily) return 'image';
  return 'text';
}

/** Whether a model belongs to the chosen filter. Text lists chat models and projectors; speech and image lists are their own kind. */
export function inFilter(model, filter) {
  const kind = modelKind(model);
  if (filter === 'all') return true;
  if (filter === 'text') return kind === 'text' || kind === 'projector';
  return kind === filter;
}

/** Language capability of a speech header: English only is stated explicitly, never implied. */
export function speechLanguage(speech) {
  if (!speech) return null;
  return speech.multilingual ? 'Multilingual' : 'English only';
}

/** Number of rows the list shows for a filter: the same rule as [inFilter], so a count always matches its list (projectors sit in Text and All). */
export function filterCount(models, filter, voicePackages = []) {
  const voices = filter === 'tts' || filter === 'all' ? voicePackages.length : 0; // Voice packages come from the bundled catalog, not the library: only All and Text to speech list them.
  return models.filter(model => inFilter(model, filter)).length + voices;
}

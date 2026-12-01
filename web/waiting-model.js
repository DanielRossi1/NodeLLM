// Notices for a request parked until a model is ready. Shown in the pending assistant bubble; the Stop control still cancels it.
export const NO_MODEL_NOTICE = 'No model is loaded. Load one from Models; your message will be sent automatically.';
export const LOADING_NOTICE = 'Waiting for the model to load…';

/** Text for a job whose status says it waits for a model; null when the job is not parked. */
export function waitingNotice(result) {
  if (result?.waitingForModel !== true) return null;
  return result.modelLoading === true ? LOADING_NOTICE : NO_MODEL_NOTICE;
}

// A history save that never settles must not hold the chat busy: after the limit it is reported as a failed save.
export const HISTORY_SAVE_LIMIT_MS = 15000;
// A run that streams is checkpointed at most this often; its terminal state and user actions are saved at once.
export const HISTORY_CHECKPOINT_MS = 15000;
export function withSaveLimit(save, limitMs = HISTORY_SAVE_LIMIT_MS, timers = globalThis) {
  let timer = null;
  const limit = new Promise((_, reject) => {
    timer = timers.setTimeout(() => reject(new Error(`no answer from the node after ${limitMs / 1000} s`)), limitMs);
  });
  return Promise.race([save, limit]).finally(() => timers.clearTimeout(timer));
}

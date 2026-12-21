/** Delay before the next status poll after the node answered 429; null for any other error, which must be rethrown. */
export function throttleDelay(error, attempt = 0) {
  if (error?.status !== 429) return null;
  const advised = Number(error.retryAfter);
  const seconds = Number.isFinite(advised) && advised > 0 ? advised : 1;
  return Math.min(30000, Math.max(1000, seconds * 1000) * 2 ** Math.min(attempt, 3));
}

export const pause = (millis) => new Promise(resolve => setTimeout(resolve, millis));

/** Wait between two polls of a run: [visible] ms, but while the page is hidden a long [hidden] ms that a return to the page ends at once. */
export function pollPause(visible = 400, hidden = 15000, doc = globalThis.document) {
  if (!doc?.hidden) return pause(visible);
  return new Promise(resolve => {
    const finish = () => { clearTimeout(timer); doc.removeEventListener?.('visibilitychange', onVisibility); resolve(); };
    const onVisibility = () => { if (!doc.hidden) finish(); };
    const timer = setTimeout(finish, hidden);
    doc.addEventListener?.('visibilitychange', onVisibility);
  });
}

/**
 * The one refresh timer of a poller. A hidden page never runs the refresh: the timer is held and a page that becomes
 * visible again refreshes at once. [clear] drops the pending refresh, [arm] schedules the next one, [dispose] ends the poller.
 */
export function pollTimer(refresh) {
  const doc = globalThis.document;
  let timer = null, paused = false, disposed = false;
  const clear = () => { clearTimeout(timer); timer = null; paused = false; };
  const fire = () => { timer = null; if (doc?.hidden) paused = true; else refresh(); };
  const onVisibility = () => { if (!doc.hidden && paused) { clear(); refresh(); } };
  doc?.addEventListener?.('visibilitychange', onVisibility);
  return {
    clear,
    arm(millis) { clear(); if (disposed) return; if (doc?.hidden) paused = true; else timer = setTimeout(fire, millis); },
    dispose() { disposed = true; clear(); doc?.removeEventListener?.('visibilitychange', onVisibility); },
  };
}

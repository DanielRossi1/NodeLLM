/** Delay before the next status poll after the node answered 429; null for any other error, which must be rethrown. */
export function throttleDelay(error, attempt = 0) {
  if (error?.status !== 429) return null;
  const advised = Number(error.retryAfter);
  const seconds = Number.isFinite(advised) && advised > 0 ? advised : 1;
  return Math.min(30000, Math.max(1000, seconds * 1000) * 2 ** Math.min(attempt, 3));
}

export const pause = (millis) => new Promise(resolve => setTimeout(resolve, millis));

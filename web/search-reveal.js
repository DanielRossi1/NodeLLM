// After a search is submitted the soft keyboard has served its purpose: it is closed so the results get the whole screen
// instead of the strip left above it, and the results are brought to the top of the scrolling page.
export function revealResults({ input, results }) {
  input?.blur?.();
  results?.scrollIntoView?.({ block: 'start' });
}

// Whether an image-generation model is loaded (capabilities.imageModel); one source for the chat template switch.
let enabled = null;
const listeners = new Set();
/** The loaded image model ({id, name, family}) or null when a text model (or none) is loaded. */
export const imageModel = () => enabled;
/** Feed a /api/capabilities reply; listeners run only when the loaded image model actually changes. */
export function set(caps) {
  const next = caps?.imageModel || null;
  if (JSON.stringify(next) === JSON.stringify(enabled)) return;
  enabled = next;
  for (const listener of [...listeners]) listener(enabled);
}
export function subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); }

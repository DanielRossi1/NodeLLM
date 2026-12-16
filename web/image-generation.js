// Whether an image-generation model is loaded (capabilities.imageModel) and whether a text model is loaded (capabilities.models).
// One prompt surface rule: the image dock is offered only when an image model is loaded AND no text model is loaded;
// otherwise the text composer is shown. The node loads one model at a time, so the two states do not overlap in practice.
import {onUserReset} from './api.js';
let enabled = null, textLoaded = false;
const listeners = new Set();
/** The loaded image model ({id, name, family}) or null; null also while a text model is loaded (see the rule above). */
export const imageModel = () => enabled;
/** Whether a text model is loaded (capabilities.models is not empty). */
export const textModelLoaded = () => textLoaded;
/** Feed a /api/capabilities reply; listeners run only when the image model or the text state actually changes. */
export function set(caps) {
  const text = Array.isArray(caps?.models) && caps.models.length > 0;
  const next = text ? null : caps?.imageModel || null;
  if (JSON.stringify(next) === JSON.stringify(enabled) && text === textLoaded) return;
  enabled = next; textLoaded = text;
  for (const listener of [...listeners]) listener(enabled);
}
export function subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); }
/** Sign-out or another key: the previous user's loaded models are forgotten until the next snapshot. */
onUserReset(() => set(null));

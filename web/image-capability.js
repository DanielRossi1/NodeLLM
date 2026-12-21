// Whether the loaded model accepts images (capabilities.imageInput) and whether a camera can be offered; one source for every attachment control.
import * as native from './native.js';
import { onUserReset } from './api.js';
let enabled = false, camera = null;
const listeners = new Set();
export const imageInput = () => enabled;
/** Feed a /api/capabilities reply; listeners run only when the answer changes (model switch, projector attach). */
export function set(caps) {
  const next = caps?.imageInput === true;
  if (next === enabled) return;
  enabled = next; if (!next) camera = null;
  for (const listener of [...listeners]) listener(enabled);
}
export function subscribe(listener) { listeners.add(listener); return () => listeners.delete(listener); }
/** Image attachments never travel to a model that cannot take them: history turns keep their text, the images stay on the node. */
onUserReset(() => set({ imageInput: false }));
export const sendable = files => enabled ? files : files.filter(file => file.kind !== 'image');
/** Hardware path only, independent of the loaded model: the app asks Android whether a camera app handles the capture intent; a LAN browser offers it only on touch devices. */
export async function captureAvailable() {
  if (!native.available()) return !!globalThis.matchMedia?.('(pointer: coarse)').matches;
  if (camera === null) { try { camera = await native.cameraAvailable(); } catch { return false; } }
  return camera;
}
/** A photo can be sent only when the loaded model accepts images and the device can capture one. */
export async function cameraAvailable() {
  return enabled && captureAvailable();
}

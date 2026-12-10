import * as api from './api.js';
import * as imageCapability from './image-capability.js';
let snapshot;
export async function refresh() {
  if (!api.connected()) return;
  try { snapshot = await api.request('/api/capabilities'); imageCapability.set(snapshot); paint(); } catch {}
}
export function paint() {
  if (!snapshot) return;
  const model = snapshot.models[0];
  const title = document.querySelector('#chat-model'); if (title) title.textContent = model?.descriptor?.name || model?.id || '';
  const empty = document.querySelector('#chat-empty-note'); if (empty) empty.textContent = snapshot.runtimeReady ? '' : 'Load a model from the Models page to get started.';
}

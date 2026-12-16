import * as api from './api.js';
import * as imageCapability from './image-capability.js';
import * as imageGeneration from './image-generation.js';
import { paintEmptyState } from './chat-empty-state.js';
let snapshot;
// A sign-out or key change drops the snapshot: the model and image model of the previous user are not shown or offered.
api.onUserReset(() => { snapshot = undefined; imageGeneration.set(null); const title = document.querySelector('#chat-model'); if (title) title.textContent = ''; });
export async function refresh() {
  if (!api.connected()) return;
  try { snapshot = await api.sessionClient()('/api/capabilities'); imageCapability.set(snapshot); imageGeneration.set(snapshot); paint(); } catch {}
}
function paint() {
  if (!snapshot) return;
  const model = snapshot.models[0];
  const title = document.querySelector('#chat-model'); if (title) title.textContent = model?.descriptor?.name || model?.id || snapshot.imageModel?.name || '';
  paintEmptyState(snapshot.runtimeReady);
}

import * as api from './api.js';
// Skills for one chat: the guides the model may read here. Null selection means the user's default (the guides left on).
// Names and descriptions come from the node and are data: always rendered with textContent by the sheet.
let catalog = [], chosen = null, chatId = null, selectionRevision = 0, catalogRevision = 0, visible = false, saveChain = Promise.resolve(), saveError = '';
const client = () => api.sessionClient();
const listeners = new Set();
// Another user's catalog and per-chat selections are dropped; late replies from the old credential are refused by the client.
api.onUserReset(() => { saveError = ''; catalog = []; chosen = null; chatId = null; visible = false; selectionRevision++; catalogRevision++; repaint(); });
/** The sheet re-renders when the selection or the catalog changes. Returns the unsubscribe. */
export const subscribe = listener => { listeners.add(listener); return () => listeners.delete(listener); };

/** The names a chat with [picked] (null: default) uses, in catalog order. Pure, so the rule is checked without a browser. */
export const selectionOf = (list, picked) => list.filter(skill => picked ? picked.has(skill.name) : skill.defaultOn).map(skill => skill.name);
/** The selection that "All" (on) or "None" (off) produces for [list]. */
export const bulkSelection = (list, on) => new Set(on ? list.map(skill => skill.name) : []);
const effective = () => selectionOf(catalog, chosen);
export const request = () => effective();
/** The reason the last selection save failed (empty when it succeeded); the sheet shows it. */
export const problem = () => saveError;
export const summary = () => !visible ? '' : catalog.length ? `${effective().length} of ${catalog.length} on` : 'No skills yet';
/** The guides offered to this chat, each with its current state; the sheet renders from this. */
export const entries = () => { const on = new Set(effective()); return catalog.map(skill => ({ ...skill, on: on.has(skill.name) })); };

/** A new chat starts with the user's default selection. */
export function reset() { saveError = ''; chosen = null; chatId = null; selectionRevision++; repaint(); }
/** Reopening a saved chat restores the selection it was sent with. */
export async function restore(id, keepProblem = false) {
  if (!keepProblem) saveError = '';
  const captured = ++selectionRevision; chatId = id; chosen = null; repaint();
  try {
    const saved = (await client()(`/api/chats/${id}/skills`)).skills;
    if (captured === selectionRevision && saved) chosen = new Set(saved);
  } catch (_) { /* no saved selection: the default applies */ }
  if (captured === selectionRevision) repaint();
}
/** Loads the catalog for the picker; [allowed] is the node's skills.read availability for this model. */
export async function refresh(allowed) {
  visible = allowed;
  if (!allowed || !api.connected()) { catalog = []; repaint(); return; }
  const captured = ++catalogRevision;
  try {
    const data = await client()('/api/skills');
    if (captured === catalogRevision) catalog = data.skills.map(skill => ({ ...skill, defaultOn: skill.defaultOn !== false }));
  } catch (_) { catalog = []; }
  if (captured === catalogRevision) repaint();
}
/** Turns one guide on or off for this chat. */
export function toggle(name, on) {
  const next = new Set(effective()); on ? next.add(name) : next.delete(name);
  chosen = next; changed();
}
/** Turns every guide on or off for this chat ("All" / "None" in the sheet). */
export function setAll(on) { chosen = bulkSelection(catalog, on); changed(); }
function changed() {
  repaint();
  if (!chatId) return;
  // The credential is captured now: a save queued before sign-out is refused, never sent with the next user's key.
  const id = chatId, skills = effective(), send = client(); saveError = '';
  // A refused save is shown and the picker is re-synced with what the node really stored, so the switches never claim a selection the node does not have.
  saveChain = saveChain.then(() => send(`/api/chats/${id}/skills`, { method: 'PUT', body: JSON.stringify({ skills }) })).catch(error => {
    if (chatId !== id) return;
    saveError = `Could not save the skills for this chat: ${error?.message || 'the node did not answer'}`;
    return restore(id, true);
  });
}

/** Binds the Skills entry in the + menu; the returned cleanup drops any request still in flight. */
export function bind() {
  repaint();
  return () => { selectionRevision++; catalogRevision++; };
}
function repaint() {
  const button = document.querySelector('#skill-picker-toggle'), count = document.querySelector('#skill-picker-count');
  if (button) button.hidden = !visible;
  if (count) count.textContent = summary();
  for (const listener of listeners) listener();
}

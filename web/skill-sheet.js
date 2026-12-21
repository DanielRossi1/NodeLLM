import { openDialog } from './dialog-open.js';
import * as picker from './skill-selection.js';
import { toggleSwitch } from './toggle-switch.js';
// Skills sheet, opened from the + menu: one switch per guide for this chat. Bottom sheet on phones, centred dialog on desktop (CSS).
// Names and descriptions are data from the node: textContent only. Closing: outside tap, Escape, Android Back (dialog[open]), the close button.
const origin = { packaged: 'Packaged', shared: 'Shared by the node', own: 'Yours' };
const node = (tag, text, className) => { const element = document.createElement(tag); element.textContent = text; if (className) element.className = className; return element; };
let dialog = null;

export const markup = () => `<dialog id="skill-sheet" class="skill-sheet" aria-labelledby="skill-sheet-title"><div class="skill-sheet-body">
<header class="skill-sheet-head"><div><h2 id="skill-sheet-title" tabindex="-1">Skills</h2><p id="skill-sheet-count" class="small muted" role="status"></p></div>
<button type="button" class="icon-button skill-sheet-close" id="skill-sheet-close" aria-label="Close skills">×</button></header>
<div class="skill-sheet-bulk" role="group" aria-label="Turn all skills on or off"><button type="button" id="skill-sheet-all">All</button><button type="button" id="skill-sheet-none">None</button></div>
<p id="skill-sheet-error" class="error small" role="alert" hidden></p><ul id="skill-sheet-list" class="skill-sheet-list"></ul><p id="skill-sheet-empty" class="small muted" hidden>This node has no skills yet. Skills appear here when they are added or created.</p>
<footer class="skill-sheet-foot"><button type="button" class="link-button" id="skill-sheet-manage">Manage skills</button></footer>
</div></dialog>`;

/** Opens the Skills page on [name] (or on the list when null); the page itself is rendered by the app. */
function openPage(name) {
  dialog.close();
  window.dispatchEvent(new CustomEvent('nodellm:open-skills', { detail: name }));
}
function row(skill) {
  const item = node('li', '', 'skill-sheet-row');
  const text = node('span', '', 'skill-sheet-text');
  text.append(node('strong', skill.name), node('span', skill.description || '', 'skill-sheet-desc'), node('small', origin[skill.source] || skill.source, 'muted'));
  const label = toggleSwitch({ label: text, ariaLabel: skill.name, checked: skill.on, onChange: checked => picker.toggle(skill.name, checked) });
  const open = node('button', '›', 'skill-sheet-open'); open.type = 'button'; open.title = `Open ${skill.name} in Skills`;
  open.setAttribute('aria-label', `Open ${skill.name} in Skills`); open.onclick = () => openPage(skill.name);
  item.append(label, open); return item;
}
/** Identity of the rows on screen: everything but the on/off state. Equal keys mean the rows can be updated in place. */
export const rowsKey = entries => JSON.stringify(entries.map(({ on, ...skill }) => skill));
let renderedKey = null;
function render() {
  const list = dialog.querySelector('#skill-sheet-list'), entries = picker.entries(), on = entries.filter(skill => skill.on).length;
  dialog.querySelector('#skill-sheet-count').textContent = picker.summary();
  const failure = dialog.querySelector('#skill-sheet-error'); failure.textContent = picker.problem(); failure.hidden = !failure.textContent;
  dialog.querySelector('#skill-sheet-all').disabled = entries.length === 0 || on === entries.length;
  dialog.querySelector('#skill-sheet-none').disabled = on === 0;
  // A toggle only flips switches: rebuilding the rows would destroy the focused switch (keyboard and screen-reader users).
  const key = rowsKey(entries);
  if (key === renderedKey) [...list.children].forEach((item, index) => { item.querySelector('input').checked = entries[index].on; });
  else { list.replaceChildren(...entries.map(row)); renderedKey = key; }
  dialog.querySelector('#skill-sheet-empty').hidden = entries.length > 0;
}
function ensure() {
  if (dialog) return;
  const host = document.createElement('div'); host.innerHTML = markup(); dialog = host.firstElementChild; document.body.append(dialog);
  dialog.querySelector('#skill-sheet-close').onclick = () => dialog.close();
  dialog.querySelector('#skill-sheet-all').onclick = () => picker.setAll(true);
  dialog.querySelector('#skill-sheet-none').onclick = () => picker.setAll(false);
  dialog.querySelector('#skill-sheet-manage').onclick = () => openPage(null);
  dialog.addEventListener('click', event => { if (event.target === dialog) dialog.close(); });
  picker.subscribe(() => { if (dialog.open) render(); });
}
/** Opens the sheet for the current chat's guides. */
export function open() { ensure(); render(); openDialog(dialog); dialog.querySelector('#skill-sheet-title').focus(); } // the title, not the close button, takes focus

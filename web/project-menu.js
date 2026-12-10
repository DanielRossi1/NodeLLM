// Project menu for the Work landing list: the project bar's actions, shown under a long-pressed row. It closes after an
// action, on Escape, when focus leaves it and when the page scrolls or resizes (it is fixed-position, so it would drift).
import {placeMenu} from './menu-place.js';
let openMenu = null;

function closeProjectMenu() {
  openMenu?.remove();
  openMenu = null;
  removeEventListener('resize', closeProjectMenu);
  document.removeEventListener('scroll', closeProjectMenu, true);
}

/** [actions] are [label, run] pairs from projectActions(project). */
export function openProjectMenu(anchor, actions, notify) {
  closeProjectMenu();
  if (!anchor.isConnected) return;
  const menu = document.createElement('div');
  menu.className = 'work-project-popover'; menu.setAttribute('role', 'menu'); menu.tabIndex = -1;
  for (const [label, run] of actions) {
    const option = document.createElement('button');
    option.type = 'button'; option.setAttribute('role', 'menuitem'); option.textContent = label;
    option.className = label === 'Delete project' ? 'danger' : 'secondary';
    option.onclick = async () => { closeProjectMenu(); try { await run(); } catch (error) { notify(error.message); } };
    menu.append(option);
  }
  menu.onkeydown = event => { if (event.key === 'Escape') { event.preventDefault(); closeProjectMenu(); anchor.focus(); } };
  menu.onfocusout = event => { if (!menu.contains(event.relatedTarget)) closeProjectMenu(); };
  anchor.after(menu);
  openMenu = menu;
  const bounds = anchor.getBoundingClientRect();
  placeMenu(menu, {left: bounds.left + 20, top: bounds.bottom + 4, flipTop: bounds.top - 4});
  menu.focus({preventScroll: true});
  addEventListener('resize', closeProjectMenu);
  document.addEventListener('scroll', closeProjectMenu, true);
}

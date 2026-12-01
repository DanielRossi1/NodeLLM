// Project menu for the Work landing list: the project bar's actions, shown under a long-pressed row. It closes after an
// action, on Escape and when focus leaves it, so it needs no global listener.
let openMenu = null;

export function closeProjectMenu() {
  openMenu?.remove();
  openMenu = null;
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
  menu.focus();
}

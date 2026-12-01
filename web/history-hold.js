// Long press (500 ms, any pointer), right click and the menu keys open a row's menu. A tap, a drag over 8 px or a
// cancelled touch (scrolling) does not. The returned function reports, once, whether the last contact opened the menu,
// so the row's click does not also open the chat or project.
export function holdable(button, open) {
  let timer = null, start = null, held = false;
  const cancel = () => { clearTimeout(timer); timer = null; };
  button.onpointerdown = event => { cancel(); held = false; start = [event.clientX, event.clientY]; timer = setTimeout(() => { timer = null; held = true; open(); }, 500); };
  button.onpointermove = event => { if (start && Math.hypot(event.clientX - start[0], event.clientY - start[1]) > 8) cancel(); };
  button.onpointerup = cancel; button.onpointercancel = cancel; button.onpointerleave = cancel;
  button.oncontextmenu = event => { event.preventDefault(); cancel(); held = true; open(); };
  button.onkeydown = event => { if (event.key === 'ContextMenu' || event.shiftKey && event.key === 'F10') { event.preventDefault(); open(); } };
  return () => { const was = held; held = false; return was; };
}

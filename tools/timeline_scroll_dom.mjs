// Minimal DOM for message-timeline geometry: a 500px viewport, spacers with their height, rows with their estimated height.
export class El {
  constructor(tag = 'div') { this.tag = tag; this.children = []; this.dataset = {}; this.style = {}; this.className = ''; this.parent = null; this.hidden = false; this.top = 0; this.handlers = {}; }
  get scrollTop() { return this.top; }
  set scrollTop(value) { this.top = Math.max(0, Math.min(value, Math.max(0, this.scrollHeight - this.clientHeight))); }
  get clientHeight() { return 500; }
  get scrollHeight() { return this.children.reduce((sum, child) => sum + child.heightPx(), 0); }
  heightPx() { return this.className === 'message-spacer' ? parseFloat(this.style.height) || 0 : (this.fixed ?? 100); }
  addEventListener(type, handler) { (this.handlers[type] ??= []).push(handler); }
  dispatch(type) { (this.handlers[type] ?? []).forEach(handler => handler()); }
  removeEventListener() {}
  insertBefore(node, before) { const at = before ? this.children.indexOf(before) : -1; node.parent = this; if (at < 0) this.children.push(node); else this.children.splice(at, 0, node); return node; }
  append(...nodes) { nodes.forEach(node => this.insertBefore(node, null)); }
  replaceChildren(...nodes) { this.children.forEach(child => child.parent = null); this.children = []; nodes.forEach(node => this.insertBefore(node, null)); }
  remove() { if (this.parent) { this.parent.children = this.parent.children.filter(child => child !== this); this.parent = null; } }
  querySelectorAll(selector) { const name = selector.replace(/^\./, ''), found = []; const walk = node => node.children.forEach(child => { if (child.className === name) found.push(child); walk(child); }); walk(this); return found; }
  setAttribute() {}
  getBoundingClientRect() {
    if (this.isScroll) return { top: 0, bottom: 500, width: 600, height: 500 };
    if (this.isRoot) return { top: -this.scroll.scrollTop, bottom: 0, width: 600, height: 0 };
    const root = this.parent; if (!root?.isRoot) return { top: 0, bottom: 0, width: 0, height: 0 };
    let offset = 0; for (const child of root.children) { if (child === this) break; offset += child.heightPx(); }
    const top = root.getBoundingClientRect().top + offset;
    return { top, bottom: top + this.heightPx(), width: 600, height: this.heightPx() - 24 };
  }
}
/** A list root inside a scroll container; the container's content height is the sum of its rows and spacers. */
export function fakeScroll() {
  const root = new El('div'), scroll = new El('div');
  root.isRoot = true; root.scroll = scroll; scroll.isScroll = true;
  Object.defineProperty(scroll, 'scrollHeight', { get() { return root.children.reduce((sum, child) => sum + child.heightPx(), 0); } });
  return { root, scroll };
}

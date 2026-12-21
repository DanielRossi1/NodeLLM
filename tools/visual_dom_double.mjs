// Minimal DOM double for export checks: real element tree, selectors used by the app, computed styles and a serializer.
import { setGlobal } from './test_globals.mjs';
const esc = value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
export class Node {
  constructor(tag, ns) { this.tag = tag; this.ns = ns; this.children = []; this.attrs = {}; this.className = ''; this.ownText = ''; this.parent = null; this.listeners = {}; this.dataset = {}; this.style = {}; }
  get classList() { return { contains: name => this.className.split(' ').includes(name) }; }
  set textContent(value) { this.ownText = String(value); this.children = []; }
  get textContent() { return this.ownText + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { for (const node of nodes) { const child = typeof node === 'string' ? Object.assign(new Node('#text'), { ownText: node }) : node; child.parent = this; this.children.push(child); } }
  replaceChildren(...nodes) { this.children = []; this.append(...nodes); }
  setAttribute(name, value) { if (name === 'class') this.className = String(value); this.attrs[name] = String(value); }
  getAttribute(name) { return this.attrs[name] ?? null; }
  removeAttribute(name) { delete this.attrs[name]; }
  addEventListener(type, fn) { this.listeners[type] = fn; }
  remove() { if (this.parent) this.parent.children = this.parent.children.filter(child => child !== this); }
  click() { this.listeners.click?.(); this.onclick?.(); }
  cloneNode() { const copy = new Node(this.tag, this.ns); copy.attrs = { ...this.attrs }; copy.className = this.className; copy.ownText = this.ownText; copy.children = this.children.map(child => { const c = child.cloneNode(); c.parent = copy; return c; }); return copy; }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
  find(tag) { return this.all().filter(node => node.tag === tag); }
  // Supports "tag", ".class" and ".class tag" (descendant), the forms the app uses.
  querySelectorAll(selector) {
    const parts = selector.trim().split(/\s+/), match = (node, part) => part === '*' || (part.startsWith('.') ? node.className.split(' ').includes(part.slice(1)) : node.tag === part);
    if (parts.length === 1) return this.all().filter(node => match(node, parts[0]));
    const [head, tail] = [parts[0], parts[1]];
    return this.all().filter(node => match(node, tail)).filter(node => { let p = node.parent; while (p) { if (match(p, head)) return true; p = p.parent; } return false; });
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
  getContext() { return { measureText: text => ({ width: String(text).length * 7 }) }; }
}
export const serialize = node => {
  if (node.tag === '#text') return esc(node.ownText);
  const attrs = { ...node.attrs }; if (node.className && !attrs.class) attrs.class = node.className;
  const open = Object.entries(attrs).map(([k, v]) => ` ${k}="${esc(v)}"`).join('');
  return `<${node.tag}${open}>${node.children.map(serialize).join('')}</${node.tag}>`;
};
export function installDom() {
  const body = new Node('body'), styleOf = node => {
    const cls = node.className || '', fill = cls.includes('chart-s0') ? 'rgb(200, 80, 10)' : cls.includes('chart-s1') ? 'rgb(10, 120, 200)' : cls.includes('chart-s2') ? 'rgb(40, 160, 90)' : 'rgb(20, 21, 22)';
    const values = { fill, stroke: 'rgb(1, 2, 3)', 'stroke-width': '1px', 'font-family': '"Inter", system-ui', 'font-size': '13px', 'text-anchor': 'middle' };
    return { fontFamily: '"Inter", system-ui', color: 'rgb(238, 243, 232)', backgroundColor: node.tag === 'figure' ? 'rgb(31, 36, 33)' : 'rgba(0, 0, 0, 0)', getPropertyValue: name => values[name] ?? '' };
  };
  globalThis.document = {
    body, createElement: tag => new Node(tag), createElementNS: (ns, tag) => new Node(tag, ns), createTextNode: text => Object.assign(new Node('#text'), { ownText: String(text) }),
  };
  setGlobal('getComputedStyle', styleOf);
  setGlobal('XMLSerializer', class { serializeToString(node) { return serialize(node); } });
  return body;
}

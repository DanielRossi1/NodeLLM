// Minimal DOM node for the diff and change-card checks: createElement, text, children, buttons and clicks.
export class Node {
  constructor(tag = 'div') { Object.assign(this, { tag, children: [], value: '', className: '', dataset: {}, hidden: false, disabled: false, open: false, type: '', onclick: null }); }
  set textContent(value) { this.value = String(value); this.children = []; }
  get textContent() { return this.value + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
  querySelectorAll(selector) { return this.all().filter(child => child.tag === selector); }
  click() { return this.onclick?.(); }
}
globalThis.document = { createElement: tag => new Node(tag) };

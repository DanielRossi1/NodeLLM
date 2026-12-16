// Minimal DOM stand-in for the Node checks of web/*.js helpers. It covers what the helpers use: elements, attributes,
// property handlers, and the browser behaviour of a checkbox (click flips it, Space is a click, a label click goes to its
// input). A click returns the handler's result so a check can await an asynchronous change.

export class FakeElement {
  constructor(tagName) {
    this.tagName = tagName.toUpperCase();
    this.children = [];
    this.attributes = new Map();
    this.textContent = '';
    this.className = '';
    this.type = '';
    this.checked = false;
    this.disabled = false;
    this.onchange = null;
  }
  setAttribute(name, value) { this.attributes.set(name, String(value)); }
  getAttribute(name) { return this.attributes.get(name) ?? null; }
  append(...nodes) { this.children.push(...nodes); }
  /** Descendant lookup by tag name only; the checks use no other selector form. */
  querySelector(tagName) {
    for (const child of this.children) {
      if (child.tagName === tagName.toUpperCase()) return child;
      const found = child.querySelector(tagName);
      if (found) return found;
    }
    return null;
  }
  /** A click flips a checkbox and fires change; a label forwards the click to its control; a disabled control ignores it. */
  click() {
    if (this.tagName === 'LABEL') return this.querySelector('input')?.click();
    if (this.disabled || this.type !== 'checkbox') return undefined;
    this.checked = !this.checked;
    return this.onchange?.();
  }
  /** Space on a focused checkbox is a click in browsers; other keys do nothing here. */
  press(key) { return key === ' ' ? this.click() : undefined; }
}

/** Installs the stand-in as the global document that settings-ui.js reads. */
export function installFakeDocument() {
  globalThis.document = { createElement: tagName => new FakeElement(tagName) };
}

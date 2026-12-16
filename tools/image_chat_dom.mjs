// Minimal DOM stand-in shared by the image chat checks: just the elements, selectors and submit that bind() uses.
export function element(tag = 'div') {
  return {
    tag, id: '', type: '', value: '', textContent: '', hidden: false, disabled: false, children: [], parent: null,
    src: '', maxLength: 0, rows: 0, min: '', max: '', step: '', placeholder: '',
    setAttribute() {}, getAttribute() { return null; }, focus() {}, remove() { this.parent?.children.splice(this.parent.children.indexOf(this), 1); },
    append(...nodes) { for (const n of nodes) { n.parent = this; n.parentElement = this; this.children.push(n); } },
    insertBefore(node) { node.parent = this; node.parentElement = this; this.children.unshift(node); },
    replaceChildren(...nodes) { this.children = []; this.append(...nodes); },
    requestSubmit() { return this.onsubmit?.({ preventDefault() {} }); },
    find(id) { return this.id === id ? this : this.children.map(c => c.find?.(id)).find(Boolean) || null; },
    findTag(tag) { return this.tag === tag ? this : this.children.map(c => c.findTag?.(tag)).find(Boolean) || null; },
  };
}
/** Installs the global document with a #composer inside a section; returns both nodes. */
export function installDom() {
  const section = element('section');
  const composer = element('form'); composer.id = 'composer'; section.append(composer);
  globalThis.document = {
    querySelector: selector => selector === '#composer' ? composer : null,
    createElement: tag => element(tag),
  };
  globalThis.fetch = async () => { throw new Error('no network in this check'); };
  return { section, composer };
}

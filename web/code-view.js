// Source editor: line numbers and a highlight layer behind a transparent textarea. Edits go through execCommand,
// so the textarea keeps its own undo and redo stack; the layer is rebuilt from the value after every change.
import { highlight } from './code-tokenize.js';
import { tabChange, enterChange } from './code-keys.js';
const element = (tag, className) => { const node = document.createElement(tag); if (className) node.className = className; return node; };

/** Highlighted DOM nodes for [value]: plain text stays a text node, other tokens get a tok-<type> span. */
export function highlightedNodes(value, language) {
  return highlight(value, language).map(token => {
    if (token.type === 'plain') return document.createTextNode(token.text);
    const span = element('span', `tok-${token.type}`); span.textContent = token.text; return span;
  });
}

export function createCodeView({ text, language, onChange, onSave, onFind }) {
  const root = element('div', 'code-view'), gutter = element('div', 'code-gutter'), stage = element('div', 'code-stage');
  const layer = element('pre', 'code-layer'), area = element('textarea', 'code-input');
  gutter.setAttribute('aria-hidden', 'true'); layer.setAttribute('aria-hidden', 'true');
  Object.assign(area, { id: 'work-code', value: text, spellcheck: false, wrap: 'off' });
  area.setAttribute('aria-label', 'File content'); area.setAttribute('autocapitalize', 'off'); area.setAttribute('autocorrect', 'off');
  stage.append(layer, area); root.append(gutter, stage);
  let lineCount = 0;

  function paint() {
    const value = area.value, count = value.split('\n').length;
    if (count !== lineCount) { lineCount = count; gutter.textContent = Array.from({ length: count }, (_, n) => n + 1).join('\n'); }
    layer.replaceChildren(...highlightedNodes(value, language), document.createTextNode(' '));
  }
  function changed() { paint(); onChange(area.value); }
  function apply({ from, to, insert, caret }) {
    area.focus(); area.setSelectionRange(from, to);
    const inserted = document.execCommand?.('insertText', false, insert) === true;
    if (!inserted) { area.setRangeText(insert, from, to, 'end'); changed(); }
    area.setSelectionRange(caret, caret);
  }
  area.oninput = changed;
  area.onscroll = () => {
    layer.style.transform = `translate(${-area.scrollLeft}px, ${-area.scrollTop}px)`;
    gutter.style.transform = `translateY(${-area.scrollTop}px)`;
  };
  area.addEventListener('keydown', event => {
    const command = (event.ctrlKey || event.metaKey) && !event.altKey, key = event.key.toLowerCase();
    if (command && key === 's') { event.preventDefault(); onSave(); }
    else if (command && key === 'f') { event.preventDefault(); onFind(); }
    else if (event.key === 'Tab') { event.preventDefault(); apply(tabChange(area.value, area.selectionStart, area.selectionEnd, event.shiftKey)); }
    else if (event.key === 'Enter' && !event.isComposing) { event.preventDefault(); apply(enterChange(area.value, area.selectionStart, area.selectionEnd)); }
  });
  paint();
  return {
    element: root, input: area,
    value: () => area.value,
    focus: () => area.focus(),
    select(start, end) { area.focus(); area.setSelectionRange(start, end); },
    undo() { area.focus(); document.execCommand?.('undo'); },
    redo() { area.focus(); document.execCommand?.('redo'); },
  };
}

// Find in the open file: case-insensitive matches, stepping with wrap-around, and a small bar above the editor.
const element = (tag, className, text) => { const node = document.createElement(tag); if (className) node.className = className; if (text != null) node.textContent = text; return node; };
const escapeRegExp = text => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** Every occurrence of [query] in [text] as {start, end}; an empty query finds nothing. */
export function findMatches(text, query) {
  if (!query) return [];
  return [...text.matchAll(new RegExp(escapeRegExp(query), 'gi'))].map(match => ({ start: match.index, end: match.index + match[0].length }));
}

/** Index after stepping [step] (+1 or -1) from [current] (-1 means nothing selected), wrapping at both ends. */
export function nextIndex(count, current, step) {
  if (count === 0) return -1;
  if (current < 0) return step > 0 ? 0 : count - 1;
  return (((current + step) % count) + count) % count;
}

/** Bar with a query field, a position counter and previous/next buttons; [view] is the code view it searches. */
export function createFindBar({ view, onClose }) {
  const bar = element('form', 'find-bar'), input = element('input', 'find-input'), count = element('span', 'find-count');
  const previous = element('button', 'secondary find-step', 'Previous'), next = element('button', 'secondary find-step', 'Next');
  const close = element('button', 'icon-button find-close', '✕');
  Object.assign(input, { type: 'search', placeholder: 'Find in file', autocomplete: 'off' });
  input.setAttribute('aria-label', 'Find in file'); count.setAttribute('role', 'status'); close.setAttribute('aria-label', 'Close find');
  previous.type = next.type = close.type = 'button';
  let matches = [], index = -1;
  const render = () => {
    if (!input.value) count.textContent = '';
    else if (!matches.length) count.textContent = 'No matches';
    else count.textContent = index < 0 ? `${matches.length} ${matches.length === 1 ? 'match' : 'matches'}` : `${index + 1} of ${matches.length}`;
  };
  function recount() { matches = findMatches(view.value(), input.value); if (index >= matches.length) index = matches.length - 1; render(); }
  function step(delta) {
    recount(); index = nextIndex(matches.length, index, delta);
    if (index >= 0) view.select(matches[index].start, matches[index].end);
    render();
  }
  input.oninput = () => { index = -1; recount(); };
  bar.onsubmit = event => { event.preventDefault(); step(1); };
  previous.onclick = () => step(-1); next.onclick = () => step(1);
  close.onclick = () => onClose();
  input.addEventListener('keydown', event => { if (event.key === 'Escape') { event.preventDefault(); onClose(); } });
  bar.append(input, count, previous, next, close);
  return { element: bar, focus: () => input.focus(), refresh: recount };
}

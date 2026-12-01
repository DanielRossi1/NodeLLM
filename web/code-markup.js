// Markup highlighting for HTML and Markdown. Source is never interpreted as markup: output only names token types.
const NAME = /[A-Za-z][\w:.-]*/y, ATTR = /[^\s"'<>=/]+/y;
const wordAt = (pattern, text, index) => { pattern.lastIndex = index; const match = pattern.exec(text); return match ? match[0] : null; };
function emitter(tokens) {
  return (type, value) => {
    if (!value) return;
    const last = tokens.at(-1);
    if (last?.type === type) last.text += value; else tokens.push({ type, text: value });
  };
}

/** Comments, tags, attribute names and quoted values of an HTML document. */
export function scanHtml(text) {
  const tokens = [], emit = emitter(tokens);
  let i = 0;
  while (i < text.length) {
    if (text.startsWith('<!--', i)) {
      const at = text.indexOf('-->', i + 4), end = at < 0 ? text.length : at + 3;
      emit('comment', text.slice(i, end)); i = end;
    } else if (text[i] === '<' && /[A-Za-z/!?]/.test(text[i + 1] ?? '')) {
      i = scanTag(text, i, emit);
    } else {
      const next = text.indexOf('<', i + 1), end = next < 0 ? text.length : next;
      emit('plain', text.slice(i, end)); i = end;
    }
  }
  return tokens;
}

function scanTag(text, start, emit) {
  let i = start + 1;
  emit('plain', '<');
  if ('/!?'.includes(text[i])) { emit('plain', text[i]); i++; }
  const name = wordAt(NAME, text, i);
  if (name) { emit('keyword', name); i += name.length; }
  while (i < text.length && text[i] !== '>' && text[i] !== '<') {
    const character = text[i];
    if (character === '"' || character === "'") {
      const close = text.indexOf(character, i + 1), end = close < 0 ? text.length : close + 1;
      emit('string', text.slice(i, end)); i = end;
    } else {
      const attribute = wordAt(ATTR, text, i);
      if (attribute) { emit('property', attribute); i += attribute.length; } else { emit('plain', character); i++; }
    }
  }
  if (text[i] === '>') { emit('plain', '>'); i++; }
  return i;
}

/** Headings, list markers, inline code and fenced code blocks of a Markdown document. */
export function scanMarkdown(text) {
  const tokens = [], emit = emitter(tokens);
  let fenced = false;
  for (const piece of text.split(/(\n)/)) {
    if (piece === '\n' || piece === '') { emit('plain', piece); continue; }
    if (/^\s*(```|~~~)/.test(piece)) { fenced = !fenced; emit('string', piece); continue; }
    if (fenced) { emit('string', piece); continue; }
    if (/^#{1,6}\s/.test(piece)) { emit('keyword', piece); continue; }
    const marker = piece.match(/^\s*(?:[-*+]|\d+\.)\s/);
    const rest = marker ? piece.slice(marker[0].length) : piece;
    if (marker) emit('marker', marker[0]);
    rest.split(/(`[^`]*`)/).forEach((part, index) => emit(index % 2 ? 'string' : 'plain', part));
  }
  return tokens;
}

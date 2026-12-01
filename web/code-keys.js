// Editing keys for the source editor. Each function describes one change; the editor applies it so undo keeps working.
export const INDENT = '  ';
const lineStartOf = (text, index) => (index <= 0 ? 0 : text.lastIndexOf('\n', index - 1) + 1);

/** Tab inserts two spaces over the selection; Shift+Tab removes up to two leading spaces of the line. */
export function tabChange(text, start, end, outdent) {
  if (!outdent) return { from: start, to: end, insert: INDENT, caret: start + INDENT.length };
  const lineStart = lineStartOf(text, start);
  const removable = text.startsWith(INDENT, lineStart) ? INDENT.length : text[lineStart] === ' ' ? 1 : 0;
  return { from: lineStart, to: lineStart + removable, insert: '', caret: Math.max(lineStart, start - removable) };
}

/** Enter starts a new line with the current indentation, plus one level after an opening bracket or a colon. */
export function enterChange(text, start, end) {
  const before = text.slice(lineStartOf(text, start), start);
  const indent = before.match(/^[ \t]*/)[0];
  const extra = /[{[(:]\s*$/.test(before) ? INDENT : '';
  const insert = `\n${indent}${extra}`;
  return { from: start, to: end, insert, caret: start + insert.length };
}

// Line diff for small texts (LCS over lines), parsing of node-supplied unified diffs, and the compact view that keeps
// changes plus a few unchanged lines around them. Ops are {type:'eq'|'add'|'del'|'hunk', text}; pure, no DOM.
export const maxCells = 1000000;
const splitLines = text => { const value = String(text).replace(/\r\n/g, '\n').replace(/\n$/, ''); return value === '' ? [] : value.split('\n'); };

/** Line diff of [before] and [after]; null when the LCS table would exceed [limit] cells (callers show a fallback). */
export function lineDiff(before, after, limit = maxCells) {
  const a = splitLines(before), b = splitLines(after), n = a.length, m = b.length, width = m + 1;
  if ((n + 1) * (m + 1) > limit) return null;
  const table = new Uint32Array((n + 1) * width);
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--)
    table[i * width + j] = a[i] === b[j] ? table[(i + 1) * width + j + 1] + 1 : Math.max(table[(i + 1) * width + j], table[i * width + j + 1]);
  const ops = [];
  let i = 0, j = 0;
  while (i < n && j < m) {
    if (a[i] === b[j]) { ops.push({ type: 'eq', text: a[i] }); i++; j++; }
    else if (table[(i + 1) * width + j] >= table[i * width + j + 1]) ops.push({ type: 'del', text: a[i++] });
    else ops.push({ type: 'add', text: b[j++] });
  }
  while (i < n) ops.push({ type: 'del', text: a[i++] });
  while (j < m) ops.push({ type: 'add', text: b[j++] });
  return ops;
}

/** Parses unified diff text. Header lines before the first hunk are skipped, so a removed line starting with "--" stays intact. */
export function parseUnified(text) {
  const ops = [];
  let inHunk = false;
  for (const line of String(text).replace(/\r\n/g, '\n').split('\n')) {
    if (line.startsWith('@@')) { inHunk = true; ops.push({ type: 'hunk', text: line }); }
    else if (!inHunk || line === '' || line.startsWith('\\')) continue; // context rows keep their leading space
    else if (line.startsWith('+')) ops.push({ type: 'add', text: line.slice(1) });
    else if (line.startsWith('-')) ops.push({ type: 'del', text: line.slice(1) });
    else ops.push({ type: 'eq', text: line.startsWith(' ') ? line.slice(1) : line });
  }
  return ops;
}

/** Segments for the compact view: {type:'lines', ops} for kept rows, {type:'gap', count} for hidden unchanged rows. */
export function compact(ops, context = 3) {
  const near = ops.map(() => false);
  let last = -Infinity;
  ops.forEach((op, index) => { if (op.type !== 'eq') last = index; if (index - last <= context) near[index] = true; });
  last = Infinity;
  for (let index = ops.length - 1; index >= 0; index--) { if (ops[index].type !== 'eq') last = index; if (last - index <= context) near[index] = true; }
  const segments = [];
  ops.forEach((op, index) => {
    const keep = op.type !== 'eq' || near[index];
    const tail = segments.at(-1);
    if (keep) {
      if (tail?.type === 'lines') tail.ops.push(op); else segments.push({ type: 'lines', ops: [op] });
    } else if (tail?.type === 'gap') tail.count++;
    else segments.push({ type: 'gap', count: 1 });
  });
  return segments;
}

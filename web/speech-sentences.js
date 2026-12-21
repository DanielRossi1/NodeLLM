// Speaking while the model writes (docs/speech.md): cuts the VISIBLE text of an answer that is still streaming into sentences that a voice can read at once,
// and plans synthesis chunks. The same rules as the node's SpokenSentenceStream / SpeechChunks (gateway): whole sentences at . ! ? … or a paragraph break, never inside
// numbers, abbreviations, URLs, file names, code blocks or list markers; very short sentences merge; a very long run is cut at a comma. Pure (no DOM, no network).
import { speakableText, splitSentences, ABBREVIATIONS, NUMBERED_ABBREVIATIONS } from './speech-text.js';

export const MINIMUM_CHARS = 20, LONG_CHARS = 200, FIRST_LONG_CHARS = 150, FIRST_SPLIT_FROM = 60, HARD_CHARS = 300;
const TERMINATORS = new Set(['.', '!', '?', '…', '。', '！', '？']);
const CLOSERS = new Set(['"', "'", '”', '’', '»', ')', ']', '」', '』', '*', '_']);
const BLOCK_LINE = /^\s{0,3}(?:[-*+]\s|\d{1,3}[.)]\s|#{1,6}\s|>|\|)/;
const CLAUSE_END = /(?<=[,;:—–])\s+/;

/** Chunks for a list of sentences: short ones merged with a neighbour, an overlong one cut at clause ends (the first sooner). */
export function planChunks(sentences, first = true) {
  const pieces = sentences.flatMap((sentence, index) => splitLong(sentence.trim(), first && index === 0)).filter(Boolean);
  const out = [];
  let carry = '';
  for (const piece of pieces) {
    const text = carry ? `${carry} ${piece}` : piece;
    if (text.length < MINIMUM_CHARS) carry = text; else { out.push(text); carry = ''; }
  }
  if (carry) { if (!out.length) out.push(carry); else out[out.length - 1] += ` ${carry}`; }
  return out;
}

function splitLong(sentence, startOfAnswer) {
  if (sentence.length <= (startOfAnswer ? FIRST_LONG_CHARS : LONG_CHARS)) return [sentence];
  const clauses = sentence.split(CLAUSE_END).flatMap(spaceSplit);
  const out = [];
  let current = '', opening = startOfAnswer;
  for (const clause of clauses) {
    if (current && ((opening && current.length >= FIRST_SPLIT_FROM) || current.length + 1 + clause.length > LONG_CHARS)) { out.push(current); current = ''; opening = false; }
    current = current ? `${current} ${clause}` : clause;
  }
  if (current) out.push(current);
  return out;
}

function spaceSplit(text) {
  const out = [];
  let rest = text.trim();
  while (rest.length > HARD_CHARS) {
    const space = rest.lastIndexOf(' ', HARD_CHARS), at = space > 0 ? space : HARD_CHARS;
    out.push(rest.slice(0, at).trim()); rest = rest.slice(at).trim();
  }
  if (rest) out.push(rest);
  return out;
}

/** One stream per answer: update(visibleSoFar) returns the sentences completed by it; finish(finalVisible) returns the rest. */
export function createSentenceStream({ minimum = MINIMUM_CHARS } = {}) {
  let text = '', consumed = 0, carry = '', finished = false, diverged = false, emitted = 0;

  const lineStart = i => i === 0 || text[i - 1] === '\n';
  function fenceAt(i) {
    let j = i;
    while (j < text.length && j - i < 3 && text[j] === ' ') j++;
    if (j >= text.length || (text[j] !== '`' && text[j] !== '~')) return null;
    let k = j;
    while (k < text.length && text[k] === text[j]) k++;
    return k - j >= 3 ? text.slice(j, k) : null;
  }
  function closeOf(marker, open, final) {
    const firstBreak = text.indexOf('\n', open);
    if (firstBreak < 0) return -1;
    let line = firstBreak + 1;
    while (line < text.length) {
      const found = text.indexOf('\n', line), end = found < 0 ? text.length : found;
      const body = text.slice(line, end).trim();
      if (body.length >= marker.length && [...body].every(ch => ch === marker[0]) && (end < text.length || final)) return end;
      line = end + 1;
    }
    return -1;
  }
  function breaksBlock(start, newline) {
    const begin = Math.max(start, text.lastIndexOf('\n', newline - 1) + 1);
    if (BLOCK_LINE.test(text.slice(begin, newline).slice(0, 8))) return true;
    let j = newline + 1;
    while (j < text.length && (text[j] === ' ' || text[j] === '\t')) j++;
    if (j >= text.length) return false;
    if (text[j] === '\n') return true;
    return BLOCK_LINE.test(text.slice(j, j + 8)) || fenceAt(j) !== null;
  }
  /** 'always': an abbreviation, initial, single letter or list number never ends a sentence; 'number': only when a number follows; else 'none'. */
  function abbreviationBefore(start, dot) {
    let tokenStart = dot;
    while (tokenStart > start && !/\s/.test(text[tokenStart - 1])) tokenStart--;
    const token = text.slice(tokenStart, dot).replace(/^["'(\[«“*_]+/, '');
    if (!token) return 'none';
    if (token.length === 1 && /\p{L}/u.test(token)) return 'always';
    if (/^\d+$/.test(token)) return !text.slice(Math.max(start, text.lastIndexOf('\n', dot) + 1), tokenStart).trim() ? 'always' : 'none';
    const lower = token.toLowerCase();
    if (ABBREVIATIONS.has(lower)) return 'always';
    if (NUMBERED_ABBREVIATIONS.has(lower)) return 'number';
    return lower.includes('.') && lower.split('.').every(part => part.length <= 1) ? 'always' : 'none';
  }
  function emit(raw, out) {
    const cleaned = splitSentences(speakableText(raw)).join(' ');
    if (!cleaned.trim()) return;
    const sentence = carry ? `${carry} ${cleaned}` : cleaned;
    if (sentence.length < minimum) carry = sentence; else { out.push(sentence); carry = ''; }
  }

  function scan(final) {
    const out = [], n = text.length;
    let start = consumed, i = start;
    const cut = (end, next = end) => { emit(text.slice(start, end), out); start = next; i = next; };
    scanning: while (i < n) {
      if (lineStart(i)) {
        const fence = fenceAt(i);
        if (fence) {
          if (i > start) emit(text.slice(start, i), out);
          start = i;
          const close = closeOf(fence, i, final);
          if (close < 0) { if (final) start = n; break scanning; }
          emit(text.slice(i, close), out); start = i = close;
          continue;
        }
      }
      const c = text[i];
      if (TERMINATORS.has(c)) {
        let last = i;
        while (last + 1 < n && TERMINATORS.has(text[last + 1])) last++;
        let after = last + 1;
        while (after < n && CLOSERS.has(text[after])) after++;
        if (after >= n && !final) break;
        if (after >= n || /\s/.test(text[after])) {
          const kind = c === '.' && last === i ? abbreviationBefore(start, i) : 'none';
          if (kind === 'always') i = after;
          else if (kind === 'number') {
            let next = after;
            while (next < n && /\s/.test(text[next])) next++;
            if (next >= n && !final) break; // what follows decides: a digit continues the reference, anything else ends the sentence
            if (next < n && /\d/.test(text[next])) i = after; else cut(after);
          } else cut(after);
        } else i = after;
      } else if (c === '\n') {
        if (i + 1 >= n && !final) break;
        if (breaksBlock(start, i)) cut(i, i + 1); else i++;
      } else if ((c === ',' || c === ';' || c === ':') && i - start >= LONG_CHARS) {
        if (i + 1 >= n && !final) break;
        if (i + 1 >= n || /\s/.test(text[i + 1])) cut(i + 1); else i++;
      } else if (c === ' ' && i - start >= HARD_CHARS) cut(i);
      else i++;
    }
    if (final) {
      if (start < n) emit(text.slice(start), out);
      if (carry) { out.push(carry); carry = ''; }
      consumed = n;
    } else consumed = start;
    emitted += out.length;
    return out;
  }

  /** A snapshot shorter than what is cut is transient (ignored, never a rewrite); one at least as long that no longer starts with it is a rewrite (diverged). */
  function accept(visible) {
    if (visible.length < consumed) return false;
    if (visible.startsWith(text.slice(0, consumed))) { text = visible; return true; }
    if (consumed === 0) { text = visible; return true; }
    diverged = true;
    return false;
  }

  return {
    update(visible) { if (finished || diverged || !accept(String(visible ?? ''))) return []; return scan(false); },
    finish(finalVisible = null) {
      if (finished) return [];
      if (!diverged && finalVisible !== null) accept(String(finalVisible));
      finished = true;
      return diverged ? [] : scan(true);
    },
    diverged: () => diverged,
    emitted: () => emitted,
  };
}

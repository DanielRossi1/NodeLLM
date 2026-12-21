// Speech text: turns an assistant answer into prose a voice can read, and cuts that prose into sentences.
// Pure functions only (no DOM, no network), so the checks run under node.

const FENCE = /^\s*(`{3,}|~{3,})/;
const TERMINATORS = new Set(['.', '!', '?', '…', '。', '！', '？']);
const CLOSERS = new Set(['"', "'", '”', '’', '»', ')', ']', '」', '』']);
/**
 * Lower case, without the final dot: Italian and English abbreviations that are never ordinary words, so a period after them never ends a sentence.
 * The same lists as the node's SpokenSentenceStream (tools/speech_sentences_checks.mjs compares them).
 */
export const ABBREVIATIONS = new Set([
  'e.g', 'i.e', 'u.s', 'a.m', 'p.m', 'mr', 'mrs', 'ms', 'mx', 'dr', 'dr.ssa', 'prof', 'proff', 'jr', 'sr', 'vs', 'etc', 'approx', 'inc', 'ltd', 'corp', 'eg', 'ie', 'dept', 'sgt', 'rev', 'hon',
  'sig', 'sigg', 'sig.ra', 'sig.na', 'sig.ri', 'dott', 'dott.ssa', 'ing', 'avv', 'geom', 'gent', 'spett', 'egr', 'cfr', 'es', 'ecc', 'pres', 'mons', 'ss', 'fr', 'lt',
]);
/** Abbreviations that are also ordinary words or months: one only counts when a number follows ("art. 5", "Dec. 12"); "Turn it on." or "I set." still end the sentence. */
export const NUMBERED_ABBREVIATIONS = new Set([
  'art', 'artt', 'fig', 'figg', 'tab', 'cap', 'capp', 'pag', 'pagg', 'pp', 'p', 'vol', 'voll', 'nr', 'n', 'num', 'no', 'nos', 'sez', 'ca', 'tel', 'cell', 'ft', 'mt',
  'jan', 'feb', 'mar', 'apr', 'jun', 'jul', 'aug', 'sep', 'sept', 'oct', 'nov', 'dec', 'gen', 'mag', 'giu', 'lug', 'ago', 'set', 'ott', 'dic',
]);
const MAXIMUM_SENTENCE = 400;

/** Markdown answer to speakable prose: code, inline code, URLs, LaTeX, tables, images and markup are dropped; words are kept. */
export function speakableText(markdown = '') {
  const withoutFences = removeFencedCode(String(markdown).replace(/\r\n?/g, '\n'));
  const withoutMath = withoutFences
    .replace(/\$\$[\s\S]*?(\$\$|$)/g, ' ')
    .replace(/\\\[[\s\S]*?(\\\]|$)/g, ' ')
    .replace(/\\\([\s\S]*?(\\\)|$)/g, ' ')
    .replace(/(^|[^\\$\w])\$(?!\s)[^$\n]{1,200}?(?<!\s)\$(?![\d\w])/g, '$1 ');
  const withoutInline = withoutMath
    .replace(/!\[[^\]\n]*\]\([^)\n]*\)/g, ' ')
    .replace(/\[\^[^\]\n]*\]/g, ' ')
    .replace(/<(?:https?|ftp):\/\/[^>\n]*>/gi, ' ')
    .replace(/`+[^`\n]*`+/g, ' ')
    .replace(/\[([^\]\n]*)\]\([^)\n]*\)/g, '$1')
    .replace(/\[\d+\]/g, ' ')
    .replace(/\b(?:https?:\/\/|www\.)\S+/gi, ' ')
    .replace(/<\/?[a-zA-Z][^>\n]*>/g, ' ');
  const lines = withoutInline.split('\n').map(line => proseLine(line)).filter(line => line !== null);
  return lines.join('\n').replace(/\n{2,}/g, '\n').trim();
}

function removeFencedCode(text) {
  const kept = [];
  let fence = null;
  for (const line of text.split('\n')) {
    const opening = FENCE.exec(line);
    if (fence) {
      if (opening && opening[1][0] === fence[0] && opening[1].length >= fence.length && line.trim() === opening[1]) fence = null;
      continue;
    }
    if (opening) { fence = opening[1]; continue; }
    kept.push(line);
  }
  return kept.join('\n');
}

function proseLine(line) {
  if (/^\s*\|/.test(line) || /^\s*\|?[\s:-]*-{3,}[\s|:-]*$/.test(line)) return null;
  if (/^\s*([-*_]\s*){3,}$/.test(line)) return null;
  const prose = line
    .replace(/^\s{0,3}#{1,6}\s+/, '')
    .replace(/^\s*>+\s?/, '')
    .replace(/^\s*(?:[-*+]|\d+[.)])\s+(?:\[[ xX]\]\s+)?/, '')
    .replace(/\\([\\`*_{}\[\]()#+\-.!|$])/g, '$1')
    .replace(/[*_~`#|]+/g, '')
    .replace(/[ \t]+/g, ' ')
    .trim();
  return prose.length ? prose : null;
}

/** Streaming sentence splitter. push(delta) returns the sentences completed so far; flush() returns the rest at the end. */
export function createSentenceSplitter({ maximumLength = MAXIMUM_SENTENCE } = {}) {
  let buffer = '';
  const cut = (final) => {
    const result = scan(buffer, final, maximumLength);
    buffer = result.rest;
    return result.sentences;
  };
  return {
    push(delta) { buffer += String(delta ?? ''); return cut(false); },
    flush() { return cut(true); },
  };
}

/** All sentences of a complete text, in order. */
export function splitSentences(text) {
  const splitter = createSentenceSplitter();
  return [...splitter.push(text), ...splitter.flush()];
}

function scan(buffer, final, maximumLength) {
  const sentences = [];
  let start = 0;
  for (let index = 0; index < buffer.length; index++) {
    const character = buffer[index];
    let end = -1, next = index + 1;
    if (character === '\n') {
      end = index;
    } else if (TERMINATORS.has(character)) {
      let last = index;
      while (last + 1 < buffer.length && TERMINATORS.has(buffer[last + 1])) last++;
      let after = last + 1;
      while (after < buffer.length && CLOSERS.has(buffer[after])) after++;
      if (after >= buffer.length && !final) return { sentences: collect(sentences), rest: buffer.slice(start) };
      const boundary = after >= buffer.length || /\s/.test(buffer[after]);
      if (boundary) {
        const kind = character === '.' && last === index ? abbreviationBefore(buffer, start, index) : 'none';
        let numberFollows = false;
        if (kind === 'number') {
          let following = after;
          while (following < buffer.length && /\s/.test(buffer[following])) following++;
          if (following >= buffer.length && !final) return { sentences: collect(sentences), rest: buffer.slice(start) }; // what follows decides
          numberFollows = following < buffer.length && /\d/.test(buffer[following]);
        }
        if (!(kind === 'always' || numberFollows)) { end = after; next = after; }
      }
    } else if (/\s/.test(character) && index - start >= maximumLength) {
      end = index;
    }
    if (end >= 0) {
      sentences.push(buffer.slice(start, end));
      start = next;
      index = next - 1;
    }
  }
  if (final) return { sentences: collect([...sentences, buffer.slice(start)]), rest: '' };
  return { sentences: collect(sentences), rest: buffer.slice(start) };
}

function collect(sentences) { return sentences.map(sentence => sentence.trim()).filter(sentence => /[\p{L}\p{N}]/u.test(sentence)); }

/** 'always' for an abbreviation or an initial, 'number' for one that counts only before a number, else 'none'. */
function abbreviationBefore(buffer, start, dot) {
  const word = /(\S+)$/.exec(buffer.slice(start, dot))?.[1].replace(/^["'«“(\[]+/, '');
  if (!word) return 'none';
  const lower = word.toLowerCase();
  if (ABBREVIATIONS.has(lower)) return 'always';
  if (NUMBERED_ABBREVIATIONS.has(lower)) return 'number';
  return /^\p{Lu}$/u.test(word) ? 'always' : 'none'; // a single capital letter is an initial, as in "J. Smith"
}

const STOPWORDS = {
  it: ['il', 'che', 'di', 'non', 'sono', 'per', 'una', 'con', 'del', 'della', 'anche', 'questo', 'questa', 'come', 'gli', 'nel', 'è', 'perché', 'più', 'quando', 'molto'],
  en: ['the', 'and', 'is', 'of', 'to', 'that', 'it', 'for', 'with', 'you', 'this', 'are', 'be', 'on', 'not', 'can', 'your', 'have', 'which', 'would', 'will'],
  es: ['el', 'los', 'las', 'que', 'y', 'es', 'por', 'una', 'para', 'pero', 'como', 'más', 'muy', 'también', 'está', 'son'],
  fr: ['le', 'les', 'et', 'est', 'des', 'une', 'pour', 'pas', 'vous', 'dans', 'qui', 'sur', 'avec', 'mais', 'sont', 'je'],
  de: ['der', 'die', 'und', 'ist', 'nicht', 'das', 'ein', 'mit', 'zu', 'auch', 'sie', 'ich', 'dem', 'den', 'aber', 'wird'],
  pt: ['não', 'uma', 'para', 'com', 'que', 'são', 'você', 'mais', 'também', 'ele', 'nós', 'do', 'da', 'os', 'muito'],
};
const STOPWORD_SETS = Object.fromEntries(Object.entries(STOPWORDS).map(([language, words]) => [language, new Set(words)]));

/** Base language tag (it, en, ...) for a text, or '' when the text does not show one clearly; scripts are checked first. */
export function detectLanguage(text = '') {
  const sample = String(text);
  if (/[\u3040-\u30ff]/.test(sample)) return 'ja';
  if (/[\u4e00-\u9fff]/.test(sample)) return 'zh';
  if (/[\u0400-\u04ff]/.test(sample)) return 'ru';
  if (/[\u0600-\u06ff]/.test(sample)) return 'ar';
  const words = sample.toLowerCase().match(/\p{L}+/gu) ?? [];
  const scores = Object.fromEntries(Object.keys(STOPWORD_SETS).map(language => [language, 0]));
  for (const word of words) for (const [language, set] of Object.entries(STOPWORD_SETS)) if (set.has(word)) scores[language]++;
  const ranked = Object.entries(scores).sort((a, b) => b[1] - a[1]);
  if (ranked[0][1] < 2 || ranked[0][1] === ranked[1][1]) return '';
  return ranked[0][0];
}

// Tokenizer for the file viewer. The texts of the returned tokens concatenate exactly to the input.
import { languageRules } from './code-languages.js';
import { scanHtml, scanMarkdown } from './code-markup.js';
const WORD = /[A-Za-z_$][\w$]*/y, CSS_WORD = /[A-Za-z_-][\w-]*/y, NUMBER = /0[xX][\da-fA-F_]+|\d[\d_]*(?:\.\d+)?(?:[eE][+-]?\d+)?|\.\d+/y;
const HASH_OR_AT = /[#@][\w-]+/y, SPACE = /\s+/y, COLON = /\s*:/y;
const matchAt = (pattern, text, index) => { pattern.lastIndex = index; const match = pattern.exec(text); return match ? match[0] : null; };
const lineEnd = (text, from) => { const at = text.indexOf('\n', from); return at < 0 ? text.length : at; };
const closeAfter = (text, from, close) => { const at = text.indexOf(close, from); return at < 0 ? text.length : at + close.length; };
const followedByColon = (text, index) => { COLON.lastIndex = index; return COLON.test(text); };

function quoteEnd(text, start) {
  const quote = text[start];
  let j = start + 1;
  while (j < text.length) {
    const character = text[j];
    if (character === quote) return j + 1;
    if (character === '\n' && quote !== '`') return j;
    j += character === '\\' ? 2 : 1;
  }
  return text.length;
}

function nextToken(text, i, rules) {
  const character = text[i];
  if (rules.block && text.startsWith(rules.block[0], i)) return { type: 'comment', end: closeAfter(text, i + rules.block[0].length, rules.block[1]) };
  if (rules.line?.some(prefix => text.startsWith(prefix, i))) return { type: 'comment', end: lineEnd(text, i) };
  const triple = rules.triple?.find(quote => text.startsWith(quote, i));
  if (triple) return { type: 'string', end: closeAfter(text, i + 3, triple) };
  if (rules.quotes.includes(character)) {
    const end = quoteEnd(text, i);
    return { type: rules.properties && followedByColon(text, end) ? 'property' : 'string', end };
  }
  if (/[0-9]/.test(character) || (character === '.' && /[0-9]/.test(text[i + 1] ?? ''))) return { type: 'number', end: i + (matchAt(NUMBER, text, i)?.length ?? 1) };
  if (rules.atRules && (character === '#' || character === '@')) {
    const word = matchAt(HASH_OR_AT, text, i);
    if (word) return { type: character === '@' ? 'keyword' : 'number', end: i + word.length };
  }
  const word = matchAt(rules.atRules ? CSS_WORD : WORD, text, i);
  if (word) {
    const end = i + word.length;
    if (rules.keywords.has(word.toLowerCase())) return { type: 'keyword', end };
    return { type: rules.properties && followedByColon(text, end) ? 'property' : 'plain', end };
  }
  return { type: 'plain', end: i + (matchAt(SPACE, text, i)?.length || 1) };
}

/** Code languages: comments, strings, numbers, keywords and property names. */
export function scanCode(text, rules) {
  const tokens = [];
  let i = 0;
  while (i < text.length) {
    const { type, end } = nextToken(text, i, rules);
    const last = tokens.at(-1);
    if (last?.type === type) last.text += text.slice(i, end); else tokens.push({ type, text: text.slice(i, end) });
    i = end;
  }
  return tokens;
}

/** Token list for [text] in [language]; unknown languages return one plain token. */
export function highlight(text, language) {
  if (language === 'html') return scanHtml(text);
  if (language === 'md') return scanMarkdown(text);
  const rules = languageRules[language];
  return rules ? scanCode(text, rules) : [{ type: 'plain', text }];
}

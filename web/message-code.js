// Small bounded lexical coloring, not a compiler or a full language parser. Source always stays literal.
const aliases = { js: 'javascript', ts: 'typescript', py: 'python', tex: 'latex', sh: 'bash', cxx: 'cpp', 'c++': 'cpp', yml: 'yaml' };
const labels = { javascript: 'JavaScript', typescript: 'TypeScript', python: 'Python', json: 'JSON', jsonc: 'JSONC',
  latex: 'LaTeX', math: 'LaTeX', sql: 'SQL', bash: 'Shell', cpp: 'C++', c: 'C', java: 'Java',
  html: 'HTML', css: 'CSS', yaml: 'YAML', csv: 'CSV', text: 'Text', plaintext: 'Text', chart: 'Chart source', diagram: 'Diagram source' };
const keywords = new Set(('async await break case catch class const continue def del delete do elif else except export extends false finally for from function if import in instanceof interface is lambda let new None not null of pass raise return SELECT FROM WHERE JOIN AS INSERT INTO UPDATE SET AND OR NOT GROUP BY ORDER LIMIT DISTINCT self super switch throw true try typeof undefined var void while with yield True False public private static int double float char boolean include struct').split(' '));
const languages = new Set(['javascript', 'typescript', 'python', 'json', 'jsonc', 'sql', 'bash', 'cpp', 'c', 'java', 'css', 'yaml', 'latex', 'math']);
export const language = value => aliases[value.toLowerCase()] || value.toLowerCase();
export function tokens(source, name) {
  const normalized = language(name);
  if (!languages.has(normalized) || source.length > 65536) return [{ text: source }];
  const tex = ['latex', 'math'].includes(normalized);
  const comment = ['python', 'bash', 'yaml'].includes(normalized) ? '#[^\\n]*' : normalized === 'sql' ? '--[^\\n]*|/\\*[\\s\\S]*?(?:\\*/|$)' : '/\\*[\\s\\S]*?(?:\\*/|$)|//[^\\n]*';
  const strings = '"(?:\\\\[\\s\\S]|[^"\\\\])*"|\'(?:\\\\[\\s\\S]|[^\'\\\\])*\'|`(?:\\\\[\\s\\S]|[^`\\\\])*`';
  const numbers = '\\b(?:0x[\\da-fA-F]+|\\d+(?:\\.\\d*)?(?:[eE][+-]?\\d+)?)\\b';
  const pattern = tex ? new RegExp('%[^\\n]*|\\\\(?:[a-zA-Z]+|[^\\s])|[{}\\[\\]^_]|' + numbers, 'g') :
    new RegExp(strings + '|' + comment + '|' + numbers + '|[a-zA-Z_$][\\w$]*', 'g');
  const result = []; let cursor = 0, count = 0;
  for (const match of source.matchAll(pattern)) {
    if (++count > 8000) break;
    if (match.index > cursor) result.push({ text: source.slice(cursor, match.index) });
    const text = match[0]; let kind;
    if (tex) kind = text.startsWith('%') ? 'comment' : text.startsWith('\\') ? 'keyword' : /^\d/.test(text) ? 'number' : 'operator';
    else if (/^["'`]/.test(text)) kind = ['json', 'jsonc'].includes(normalized) && /^\s*:/.test(source.slice(match.index + text.length)) ? 'property' : 'string';
    else if (/^(#|\/\/|\/\*|--)/.test(text)) kind = 'comment';
    else if (/^\d/.test(text)) kind = 'number';
    else if (keywords.has(text) || normalized === 'sql' && keywords.has(text.toUpperCase())) kind = 'keyword';
    result.push({ text, kind }); cursor = match.index + text.length;
  }
  if (cursor < source.length) result.push({ text: source.slice(cursor) });
  return result;
}
const node = (tag, text) => { const value = document.createElement(tag); if (text != null) value.textContent = text; return value; };
export function append(root, source, name = '') {
  const normalized = language(name), label = labels[normalized] || name || 'Code';
  const kind = ['latex', 'math'].includes(normalized) ? 'latex' : ['json', 'jsonc', 'yaml', 'csv'].includes(normalized) ? 'data' : 'code';
  const box = node('div'); box.className = 'code-block'; box.dataset.contentKind = kind;
  box.dataset.language = labels[normalized] ? normalized : 'plain';
  box.setAttribute('role', 'region'); box.setAttribute('aria-label', `${label} ${kind === 'code' ? 'code' : 'source'} block`);
  const header = node('div'); header.className = 'code-header';
  header.append(node('span', label));
  const copy = node('button', 'Copy'); copy.type = 'button'; copy.className = 'code-copy';
  copy.setAttribute('aria-label', `Copy ${label} source`);
  copy.onclick = async () => { try { await navigator.clipboard.writeText(source); copy.textContent = 'Copied'; } catch { copy.textContent = 'Copy unavailable'; } };
  header.append(copy);
  const pre = node('pre'), code = node('code'); pre.tabIndex = 0; pre.setAttribute('aria-label', `${label} source, scroll to read`);
  for (const token of tokens(source, normalized)) {
    if (!token.kind) code.append(document.createTextNode(token.text));
    else { const span = node('span', token.text); span.className = `syntax-${token.kind}`; code.append(span); }
  }
  pre.append(code); box.append(header, pre); root.append(box); return box;
}

import assert from 'node:assert/strict';
import { append, tokens, language } from '../web/message-code.js';
import { render } from '../web/message-markdown.js';
import { setGlobal } from './test_globals.mjs';
class Node {
  children = []; dataset = {}; attrs = {}; style = {}; value = '';
  constructor(tag) { this.tag = tag; }
  set textContent(value) { this.value = String(value); this.children = []; }
  get textContent() { return this.value + this.children.map(node => node.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.value = ''; this.children = nodes; }
  setAttribute(name, value) { this.attrs[name] = String(value); }
  all() { return this.children.flatMap(node => [node, ...node.all()]); }
}
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => Object.assign(new Node('#text'), { value: text }) };
let copied = null;
setGlobal('navigator', { clipboard: { writeText: async text => { copied = text; } } });
const cases = [
  ['js', 'const x = "<img src=x onerror=fail>"; // note\nreturn 42;'],
  ['py', '# Note\ndef hello():\n    return "# string"'],
  ['json', '{"user": "<script>", "value": 12.5, "ok": true}'],
  ['tex', String.raw`% Source only\n\frac{a_1}{2} + \%`],
  ['sql', "select name FROM users WHERE id = 42 -- comment"],
  ['unknown', '<script>never execute</script>\n  keep spaces\t🚀'],
  ['bash', '# Comment\necho "hello"'],
];
for (const [lang, source] of cases) {
  assert.equal(tokens(source, lang).map(token => token.text).join(''), source, 'Lexical coloring preserves every character');
  const root = new Node('div'), box = append(root, source, lang), code = root.all().find(node => node.tag === 'code');
  assert.equal(code.textContent, source); assert.equal(root.all().find(node => node.tag === 'pre').tabIndex, 0);
  assert(root.all().every(node => !['script', 'img', 'iframe'].includes(node.tag)));
  await root.all().find(node => node.className === 'code-copy').onclick(); assert.equal(copied, source);
  assert.equal(box.dataset.contentKind, lang === 'tex' ? 'latex' : lang === 'json' ? 'data' : 'code');
}
assert.equal(language('JS'), 'javascript'); assert.equal(language('tex'), 'latex');
assert(tokens('const x = 42; // comment', 'js').some(token => token.kind === 'keyword' && token.text === 'const'));
assert(tokens('{"x": "value"}', 'json').some(token => token.kind === 'property' && token.text === '"x"'));
assert(tokens(String.raw`\frac{1}{2}`, 'latex').some(token => token.kind === 'keyword' && token.text === '\\frac'));
assert(tokens('"// literal"', 'js').every(token => token.kind !== 'comment'));
assert.deepEqual(tokens('x'.repeat(65537), 'js'), [{ text: 'x'.repeat(65537) }]);
const long = 'const x = 1; '.repeat(4000); assert.equal(tokens(long, 'js').map(token => token.text).join(''), long);
const root = new Node('div');
render(root, 'Normal prose.\n```python\nprint(42)\n```\n```latex\n\\frac{1}{2}\n```\n```json\n{"ok":true}\n```\nNormal again.');
assert.equal(root.children.filter(node => node.tag === 'p').length, 2);
assert.deepEqual(root.children.filter(node => node.className === 'code-block').map(node => node.dataset.contentKind), ['code', 'latex', 'data']);
assert.deepEqual(root.children.filter(node => node.className === 'code-block').map(node => node.children[0].children[0].textContent), ['Python', 'LaTeX', 'JSON']);
let typeset = 0; globalThis.katex = { render() { typeset++; } };
render(root, '```latex\n$$x^2$$\n```\nFormula: $x^2$'); assert.equal(typeset, 1, 'LaTeX source stays literal; only actual math delimiters typeset');
globalThis.navigator.clipboard.writeText = async () => { throw Error('Unavailable'); };
const box = append(new Node('div'), 'value', 'text'), button = box.all().find(node => node.tag === 'button');
await button.onclick(); assert.equal(button.textContent, 'Copy unavailable');
console.log('Content blocks passed: prose/code/LaTeX/data separation, bounded lexical coloring, exact copy, plain fallback, no HTML execution or automatic TeX rendering');

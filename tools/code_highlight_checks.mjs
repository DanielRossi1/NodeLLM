// Source editor helpers: tokenizer per language (texts must rebuild the source), editing keys and find stepping.
import assert from 'node:assert/strict';
const { highlight } = await import('../web/code-tokenize.js');
const { languageOf } = await import('../web/code-languages.js');
const { tabChange, enterChange, INDENT } = await import('../web/code-keys.js');
const { findMatches, nextIndex } = await import('../web/code-find.js');

const kinds = (text, language) => highlight(text, language).filter(token => token.type !== 'plain').map(token => `${token.type}:${token.text}`);
const samples = {
  js: 'const a = 0x1F; // note\n/* block\ncomment */ function f(x) { return "s\\"q" + `t\n${x}`; }',
  py: 'def f(x):\n    """doc\n    string"""\n    return None  # done\n\nprint(3.5e2, \'it\')',
  lua: 'local t = {} --[[ long\ncomment ]] -- short\nif x then return nil end',
  sql: "SELECT id, name FROM users WHERE id = 3 -- tail\n/* c */ AND name = 'Ann'",
  css: '@media (min-width: 10px) { .a { color: #fff; margin: 4px } }\n/* note */',
  json: '{ "name": "Ana", "n": -1.5e3, "ok": true, "nil": null }',
  html: '<!doctype html><!-- hi --><a href="x.html" class=\'big\'>Link</a>',
  md: '# Title\n- item `code`\n```js\nlet x = 1;\n```\nplain text',
};

// The concatenated token texts must equal the input exactly, for every language and for unknown types.
for (const [language, text] of Object.entries(samples)) {
  assert.equal(highlight(text, language).map(token => token.text).join(''), text, `${language} keeps every character`);
}
assert.equal(highlight('x = 1', 'txt').map(token => token.text).join(''), 'x = 1');
assert.deepEqual(highlight('', 'js'), [], 'empty source has no tokens');
assert.deepEqual(highlight('plain words', 'unknown'), [{ type: 'plain', text: 'plain words' }]);

assert.ok(kinds(samples.js, 'js').includes('keyword:function') && kinds(samples.js, 'js').includes('number:0x1F'), 'keywords and hex numbers');
assert.ok(kinds(samples.js, 'js').includes('comment:// note') && kinds(samples.js, 'js').includes('comment:/* block\ncomment */'), 'line and block comments');
assert.ok(kinds(samples.js, 'js').includes('string:"s\\"q"') && kinds(samples.js, 'js').some(item => item.startsWith('string:`t')), 'escaped quotes and template strings');
assert.deepEqual(kinds('let letter = 1', 'js'), ['keyword:let', 'number:1'], 'identifiers that contain keywords stay plain');
assert.ok(kinds(samples.py, 'py').includes('comment:# done') && kinds(samples.py, 'py').includes('keyword:None'), 'python comments and keywords');
assert.ok(kinds(samples.py, 'py').some(item => item.startsWith('string:"""doc')), 'triple-quoted strings span lines');
assert.ok(kinds(samples.py, 'py').includes("string:'it'") && kinds(samples.py, 'py').includes('number:3.5e2'));
assert.ok(kinds(samples.lua, 'lua').includes('comment:--[[ long\ncomment ]]') && kinds(samples.lua, 'lua').includes('comment:-- short'), 'lua block and line comments');
assert.ok(kinds(samples.lua, 'lua').includes('keyword:local') && kinds(samples.lua, 'lua').includes('keyword:nil'));
assert.ok(kinds(samples.sql, 'sql').includes('keyword:SELECT') && kinds(samples.sql, 'sql').includes('keyword:WHERE'), 'SQL keywords ignore case');
assert.ok(kinds(samples.sql, 'sql').includes('comment:-- tail') && kinds(samples.sql, 'sql').includes("string:'Ann'"));
assert.ok(kinds(samples.css, 'css').includes('property:color') && kinds(samples.css, 'css').includes('property:margin'), 'css property names');
assert.ok(kinds(samples.css, 'css').includes('keyword:@media') && kinds(samples.css, 'css').includes('number:#fff') && kinds(samples.css, 'css').includes('comment:/* note */'));
assert.ok(kinds(samples.json, 'json').includes('property:"name"') && kinds(samples.json, 'json').includes('string:"Ana"'), 'json keys differ from values');
assert.ok(kinds(samples.json, 'json').includes('keyword:true') && kinds(samples.json, 'json').includes('keyword:null'));
assert.ok(kinds(samples.json, 'json').includes('number:1.5e3'), 'json numbers, minus sign stays plain');
assert.ok(kinds(samples.html, 'html').includes('comment:<!-- hi -->') && kinds(samples.html, 'html').includes('keyword:a'));
assert.ok(kinds(samples.html, 'html').includes('property:href') && kinds(samples.html, 'html').includes('string:"x.html"') && kinds(samples.html, 'html').includes("string:'big'"));
assert.ok(kinds(samples.md, 'md').includes('keyword:# Title') && kinds(samples.md, 'md').includes('marker:- ') && kinds(samples.md, 'md').includes('string:`code`'));
assert.ok(kinds(samples.md, 'md').includes('string:let x = 1;'), 'fenced code is not read as Markdown');

assert.equal(languageOf('src/Main.PY'), 'py');
assert.equal(languageOf('docs/readme.markdown'), 'md');
assert.equal(languageOf('.env'), '', 'dotfiles are plain');
assert.equal(languageOf('notes.txt'), '');

// Editing keys: Tab inserts two spaces, Shift+Tab removes them, Enter keeps indentation and opens a level after brackets.
assert.deepEqual(tabChange('abc', 1, 1, false), { from: 1, to: 1, insert: INDENT, caret: 3 });
assert.deepEqual(tabChange('  x = 1', 4, 4, true), { from: 0, to: 2, insert: '', caret: 2 });
assert.deepEqual(tabChange(' x', 0, 0, true), { from: 0, to: 1, insert: '', caret: 0 });
assert.deepEqual(tabChange('x', 0, 0, true), { from: 0, to: 0, insert: '', caret: 0 });
assert.deepEqual(enterChange('    return 1', 12, 12), { from: 12, to: 12, insert: '\n    ', caret: 17 });
assert.deepEqual(enterChange('def f():', 8, 8).insert, '\n' + INDENT, 'colon opens a level');
assert.equal(enterChange('if (a) {', 8, 8).insert, `\n${INDENT}`);
assert.equal(enterChange('a\n  b', 5, 5).insert, '\n  ', 'the indentation of the current line is copied');
assert.equal(enterChange('x', 0, 0).insert, '\n');

// Find: case-insensitive, literal (no regex meaning), stepping wraps both ways.
assert.deepEqual(findMatches('Foo foo fOO', 'foo').map(match => match.start), [0, 4, 8]);
assert.deepEqual(findMatches('a.b axb a.b', 'a.b').map(match => match.start), [0, 8], 'dots are literal');
assert.deepEqual(findMatches('anything', ''), []);
assert.equal(findMatches('abc', 'b')[0].end, 2);
assert.equal(nextIndex(3, -1, 1), 0); assert.equal(nextIndex(3, -1, -1), 2);
assert.equal(nextIndex(3, 2, 1), 0); assert.equal(nextIndex(3, 0, -1), 2); assert.equal(nextIndex(0, -1, 1), -1);
console.log('Code highlight checks passed: languages, comments and strings, markup, keys, find stepping');

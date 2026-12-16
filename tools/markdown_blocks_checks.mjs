// Regression: block rendering of list continuations, table alignment rules and the display truncation notice.
import assert from 'node:assert/strict';
import {render} from '../web/message-markdown.js';
class Node {
  constructor(tag = 'text', value = '') { this.tag = tag; this.value = value; this.children = []; this.attrs = {}; this.style = {}; }
  set textContent(text) { this.value = String(text); this.children = []; }
  get textContent() { return this.value + this.children.map(child => child.textContent).join(''); }
  set className(value) { this.cls = value; }
  get className() { return this.cls || ''; }
  set href(value) { this.attrs.href = value; }
  get href() { return this.attrs.href; }
  set title(value) {} set target(value) {} set rel(value) {} set tabIndex(value) {} set hidden(value) {}
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = [...nodes]; this.value = ''; }
  setAttribute(name, value) { this.attrs[name] = String(value); }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
}
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => new Node('text', text) };
const render1 = text => { const root = new Node('div'); render(root, text); return root; };
const items = root => root.all().filter(node => node.tag === 'li');

// A wrapped line without a marker stays in the item above it.
const wrapped = render1('- first item that\n  wraps onto a second line\n- second item');
assert.equal(wrapped.all().filter(node => node.tag === 'ul').length, 1, 'the wrapped line keeps one list');
assert.equal(items(wrapped).length, 2, 'the wrapped line does not create an item');
assert.equal(items(wrapped)[0].textContent, 'first item that wraps onto a second line');
assert.equal(items(wrapped)[1].textContent, 'second item');

// A blank line, heading or quote still ends the list.
const blank = render1('- one\n\nAfter the list');
assert.ok(blank.all().some(node => node.tag === 'p' && node.textContent === 'After the list'), 'a blank line ends the list');
const heading = render1('- one\n## Next section');
assert.ok(heading.all().some(node => node.tag === 'h3'), 'a heading starts a new block after a list');
const quote = render1('- one\n> quoted');
assert.ok(quote.all().some(node => node.tag === 'blockquote'), 'a quote starts a new block after a list');

// Alignment separators of one to three dashes, with or without colons, make a table.
for (const rule of [':-:|--:|:--', '---|---|---', ':---:|---:|:---']) {
  const table = render1(`| a | b | c |\n|${rule}|\n| 1 | 2 | 3 |`);
  assert.ok(table.all().some(node => node.tag === 'table'), `the rule ${rule} makes a table`);
}
const aligned = render1('| a | b | c |\n|:-:|--:|:--|\n| 1 | 2 | 3 |');
const headers = aligned.all().filter(node => node.tag === 'th');
assert.deepEqual(headers.map(cell => cell.style.textAlign), ['center', 'right', 'left']);

// Text past the 128000-character limit is marked as truncated instead of dropped silently.
const long = render1('a'.repeat(128500));
assert.ok(long.all().some(node => node.tag === 'p' && node.textContent === 'Message truncated for display'), 'truncation is announced');
assert.equal(render1('short').all().some(node => node.textContent === 'Message truncated for display'), false, 'short messages get no notice');

console.log('Markdown block checks PASS: wrapped list lines stay in their item, alignment rules make tables, truncation is announced');

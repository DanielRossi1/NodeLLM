// Characterization of Markdown links in model replies: a labelled link shows its label, bare URLs stay text, and the link policy holds.
import assert from 'node:assert/strict';
import {render} from '../web/message-markdown.js';
class Node {
  constructor(tag = 'text', value = '') { this.tag = tag; this.value = value; this.children = []; }
  set textContent(text) { this.value = String(text); this.children = []; }
  get textContent() { return this.value + this.children.map(child => child.textContent).join(''); }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = [...nodes]; this.value = ''; }
  all() { return this.children.flatMap(child => [child, ...child.all()]); }
}
globalThis.document = { createElement: tag => new Node(tag), createTextNode: text => new Node('text', text) };
const render1 = text => { const root = new Node('div'); render(root, text); return root; };
const anchors = root => root.all().filter(node => node.tag === 'a');
const paragraph = text => { const root = render1(text); return root.all().find(node => node.tag === 'p'); };

// A labelled link shows its label, not its address, and keeps the link policy.
{
  const root = render1('[Esempio](https://example.com)');
  const [link] = anchors(root);
  assert.equal(anchors(root).length, 1);
  assert.equal(link.textContent, 'Esempio');
  assert.equal(link.href, 'https://example.com/');
  assert.equal(link.target, '_blank');
  assert.equal(link.rel, 'noopener noreferrer');
}

// Inside a sentence, a trailing period or parenthesis, a list item and bold: the label is the link text and the rest stays text.
assert.equal(paragraph('Answer with the link [Esempio](https://example.com) here.').textContent, 'Answer with the link Esempio here.');
assert.equal(anchors(render1('Answer with the link [Esempio](https://example.com) here.'))[0].textContent, 'Esempio');
assert.equal(paragraph('[Esempio](https://example.com).').textContent, 'Esempio.');
assert.equal(paragraph('(see [Esempio](https://example.com/a_(b)))').textContent, '(see Esempio)');
assert.equal(anchors(render1('(see [Esempio](https://example.com/a_(b)))'))[0].href, 'https://example.com/a_(b)');
{
  const root = render1('- [Esempio](https://example.com)\n- second [Two](https://example.org/x?q=1&r=2)');
  const items = root.all().filter(node => node.tag === 'li');
  assert.deepEqual(items.map(item => item.textContent), ['Esempio', 'second Two']);
  assert.deepEqual(anchors(root).map(link => link.textContent), ['Esempio', 'Two']);
}
assert.equal(anchors(render1('**[Esempio](https://example.com)**'))[0].textContent, 'Esempio');

// A bare URL is plain text: the renderer does not autolink it, so it never appears as a link reading only the address.
assert.equal(anchors(render1('Visit https://example.com/path.')).length, 0);
assert.equal(paragraph('Visit https://example.com/path.').textContent, 'Visit https://example.com/path.');
assert.equal(anchors(render1('<https://example.com>')).length, 0);

// The link policy: only public http(s) destinations become links; the rest stays as the literal Markdown text.
for (const unsafe of ['[No](javascript:alert(1))', '[Local](http://localhost/admin)', '[Loop](http://[::1]/x)']) {
  assert.equal(anchors(render1(unsafe)).length, 0, unsafe);
  assert.equal(paragraph(unsafe).textContent, unsafe, unsafe);
}
console.log('Markdown link checks passed: labels, sentences, lists, punctuation, bare URLs as text, link policy');

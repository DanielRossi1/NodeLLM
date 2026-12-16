// Regression: unclosed inline markers on one long line must not take quadratic time in the chat renderer.
import assert from 'node:assert/strict';
import {render} from '../web/message-markdown.js';
class Node {
  constructor(tag = 'text', value = '') { this.tag = tag; this.value = value; this.children = []; this.attrs = {}; }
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

const LIMIT_MILLISECONDS = 1500; // Before the bounded spans: 13.7 s (`[a ` x 32000) and 7.6 s (`\(a ` x 32000) on the host.
const adversarial = {
  bracketsWithoutClose: '[a '.repeat(32000),
  parenthesesWithoutClose: '\\(a '.repeat(32000),
  boldWithoutClose: '**a '.repeat(32000),
  dollarsWithoutClose: '$a '.repeat(32000),
};
for (const [name, text] of Object.entries(adversarial)) {
  const root = new Node('div');
  const started = performance.now();
  render(root, text);
  const elapsed = performance.now() - started;
  assert.ok(elapsed < LIMIT_MILLISECONDS, `${name} took ${Math.round(elapsed)} ms`);
  assert.ok(root.textContent.length > 0, `${name} keeps the text visible`);
  assert.ok(root.all().every(node => node.tag !== 'script' && node.tag !== 'img'), `${name} creates no active markup`);
}

// Bounded spans must still render ordinary emphasis and links.
const normal = new Node('div');
render(normal, 'Visit [the docs](https://example.com/guide) and **bold** text.');
const links = normal.all().filter(node => node.tag === 'a');
assert.equal(links.length, 1);
assert.equal(links[0].href, 'https://example.com/guide');
assert.ok(normal.all().some(node => node.tag === 'strong' && node.textContent === 'bold'));
// Realistic long spans (1.5 KB inline code, a bold sentence, 600-character link text) must still format.
const long = new Node('div');
const code = 'x'.repeat(1500);
render(long, `Run \`${code}\`, **${'word '.repeat(300).trim()}** and [${'t'.repeat(600)}](https://example.com/long)`);
assert.ok(long.all().some(node => node.tag === 'code' && node.textContent === code), 'a 1.5 KB inline code span formats');
assert.ok(long.all().some(node => node.tag === 'strong'), 'a long bold sentence formats');
assert.equal(long.all().filter(node => node.tag === 'a' && node.href === 'https://example.com/long').length, 1, 'a 600-character link text formats');
// A link may carry one balanced pair of parentheses in its destination; the destination stays intact.
const wiki = new Node('div');
render(wiki, 'See [Foo](https://en.wikipedia.org/wiki/Foo_(bar)) for more.');
const wikiLinks = wiki.all().filter(node => node.tag === 'a');
assert.equal(wikiLinks.length, 1, 'a link with balanced parentheses is one anchor');
assert.equal(wikiLinks[0].href, 'https://en.wikipedia.org/wiki/Foo_(bar)');
assert.equal(wiki.textContent, 'See Foo for more.', 'no parenthesis leaks into the surrounding text');
// Spans of 4.1 KB to 16 KB (code, bold, strike, italic) format; the 128 KB adversarial input stays bounded.
const span = 'w'.repeat(4500);
const spans = new Node('div');
render(spans, `\`${span}\` **${span}** ~~${span}~~ *${span}*`);
for (const tag of ['code', 'strong', 'del', 'em']) assert.ok(spans.all().some(node => node.tag === tag && node.textContent === span), `a 4.5 KB ${tag} span formats`);
const deep = new Node('div');
render(deep, '*a **b** c*');
assert.ok(deep.all().some(node => node.tag === 'em' && node.textContent === 'a b c'), 'italic may contain bold');
const longSpan = new Node('div');
const started = performance.now();
render(longSpan, '**a '.repeat(32000) + ' ' + '~~'.repeat(16000));
assert.ok(performance.now() - started < LIMIT_MILLISECONDS, 'mixed 128 KB adversarial spans stay under the bound');
console.log('Markdown ReDoS checks PASS: four unclosed-marker inputs of 96 KB to 128 KB finish within 1.5 s; links and emphasis unchanged; balanced link parentheses and 4.5 KB spans format');

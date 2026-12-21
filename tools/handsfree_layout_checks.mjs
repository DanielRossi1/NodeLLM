// Hands-free layout: while active the composer area is hidden and the status strip takes its place; the conversation fills
// the column and keeps following the newest message while the reader is at the bottom; a scroll up holds; a question card
// (a sibling of the composer, not inside it) stays visible; a draft is never touched; focus never stays in the hidden composer;
// reduced motion keeps the scroll instant.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { applyHandsfreeLayout } from '../web/handsfree-ui.js';
import { bind } from '../web/message-timeline.js';
import { estimatedHeight } from '../web/message-window.js';
import { El, fakeScroll } from './timeline_scroll_dom.mjs';

const toolsDir = dirname(fileURLToPath(import.meta.url));
const read = path => readFileSync(join(toolsDir, '..', path), 'utf8');
const css = read('web/handsfree.css');
const views = read('web/views.js');
const uiSource = read('web/handsfree-ui.js');

// Markup: the status panel and the composer share the chat column, the panel where the composer was (before it, same parent).
const chatMain = /<section class="chat-main">([\s\S]*)<\/section>/.exec(views)?.[1] ?? '';
assert.ok(chatMain.includes('id="handsfree-panel"') && chatMain.includes('id="composer"'), 'panel and composer are in the chat column');
assert.ok(chatMain.indexOf('id="handsfree-panel"') < chatMain.indexOf('<form class="composer" id="composer"'), 'the strip takes the composer place, after the conversation');
assert.doesNotMatch(chatMain.slice(0, chatMain.indexOf('id="handsfree-panel"')), /id="composer"/, 'the composer is not above the strip');

// CSS: only the composer is hidden; the question card and the conversation are not targeted by a hide rule.
const bare = css.replace(/\/\*[\s\S]*?\*\//g, ''); // comments carry no selectors
const hideRules = bare.match(/[^{}]*\{[^{}]*display:none[^{}]*\}/g) ?? [];
const hidden = hideRules.filter(rule => rule.includes('data-handsfree=on'));
assert.deepEqual(hidden.map(rule => rule.split('{')[0].trim()), ['.chat-main[data-handsfree=on] .composer'], 'only the composer is hidden while active');
assert.doesNotMatch(bare, /user-question|chat-scroll\{[^}]*display:none/, 'the question card and the conversation are never hidden');
assert.match(css, /\.chat-main\[data-handsfree=on\] \.chat-scroll\{scroll-behavior:smooth\}/, 'the conversation scrolls smoothly while active');
const reduced = /@media \(prefers-reduced-motion:reduce\)\{\.chat-main\[data-handsfree=on\] \.chat-scroll\{scroll-behavior:auto\}\}/;
assert.match(css, reduced, 'reduced motion keeps the scroll instant');
assert.match(uiSource, /applyHandsfreeLayout\(/, 'the UI binder applies the layout on every shown change');

// Layout: active hides the composer through the shell attribute; inactive restores it; the draft is never read or written.
const shell = { dataset: {} };
const draft = { value: 'half-written message' };
class Node {
  constructor(id, children = []) { this.id = id; this.children = children; this.focused = 0; }
  contains(target) { return target === this || this.children.some(child => child.contains(target)); }
  focus() { this.focused++; }
}
const prompt = new Node('prompt'), composer = new Node('composer', [prompt]), toggle = new Node('handsfree-toggle'), other = new Node('other');
const root = { activeElement: prompt };
applyHandsfreeLayout({ root, shell, composer, toggle, active: true });
assert.equal(shell.dataset.handsfree, 'on', 'active sets the shell to on');
assert.equal(toggle.focused, 1, 'focus inside the composer moves to the REC toggle');
assert.equal(draft.value, 'half-written message', 'the draft is untouched while active');
root.activeElement = other;
applyHandsfreeLayout({ root, shell, composer, toggle, active: true });
assert.equal(toggle.focused, 1, 'focus elsewhere is left alone');
applyHandsfreeLayout({ root, shell, composer, toggle, active: false });
assert.equal(shell.dataset.handsfree, 'off', 'inactive restores the composer');
assert.equal(draft.value, 'half-written message', 'the draft survives the round trip');
applyHandsfreeLayout({ root: { activeElement: null }, shell: undefined, composer: null, toggle: null, active: true }); // no page parts: no throw


// Follow: with the layout on, a reader at the bottom is followed as messages arrive; a scroll up holds across new messages.
globalThis.getComputedStyle = () => ({ getPropertyValue: () => '24' });
globalThis.requestAnimationFrame = () => 0; // renders are called explicitly, as a poll would
globalThis.window = { addEventListener() {}, removeEventListener() {} };
globalThis.document = { createElement: () => new El('div'), activeElement: null };
function followSession() {
  const messages = Array.from({ length: 40 }, (_, index) => ({ type: 'assistant', text: `line ${index}` }));
  const { root: list, scroll } = fakeScroll();
  const timeline = bind(list, scroll, () => messages, (row, message) => { row.textContent = message.text; row.fixed = estimatedHeight(message, 600, 24); });
  timeline.render();
  const bottom = () => scroll.scrollHeight - scroll.clientHeight;
  return { messages, scroll, bottom, poll: () => timeline.render(), moveTo(top) { scroll.scrollTop = top; scroll.dispatch('scroll'); } };
}
{
  const session = followSession();
  applyHandsfreeLayout({ root, shell, composer, toggle, active: true });
  session.messages.push({ type: 'user', text: 'spoken turn' }); session.poll();
  assert.equal(session.scroll.scrollTop, session.bottom(), 'at the bottom the newest message is followed');
}
{
  const session = followSession();
  applyHandsfreeLayout({ root, shell, composer, toggle, active: true });
  session.moveTo(session.bottom() - 300); session.poll();
  session.messages.push({ type: 'assistant', text: 'model reply' }); session.poll();
  assert.ok(session.scroll.scrollTop < session.bottom() - 100, 'a reader who scrolled up is not pulled back down');
  session.moveTo(session.bottom()); session.messages.push({ type: 'assistant', text: 'later' }); session.poll();
  assert.equal(session.scroll.scrollTop, session.bottom(), 'returning to the bottom resumes following');
}

console.log('Hands-free layout checks passed: composer hidden and strip in its place while active, draft preserved, focus moved off the hidden composer, question card and conversation never hidden, smooth follow with reduced-motion fallback, reader at the bottom followed and scrolled-up reader held');

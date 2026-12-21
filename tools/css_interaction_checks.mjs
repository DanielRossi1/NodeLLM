// Interaction CSS contracts: global reduced-motion rule, one focus ring for interactive elements, no silent outline removal,
// and scroll padding on the chat scroller so a focused control is not hidden under the sticky jump button.
import assert from 'node:assert/strict';
import { cssFiles, parseBlocks, readCss } from './theme_palette_lib.mjs';

// Outline removal is allowed only where the element draws its own focus state (documented reason).
const OUTLINE_EXCEPTIONS = new Map([
  ['chart.css|.chart-plot [tabindex]:focus-visible', 'chart plot draws a stroke focus state'],
  ['chat-shell.css|.composer textarea:focus-visible', 'composer draws its focus state on the container'],
  ['chat-shell.css|.composer-menu:focus', 'non-interactive dialog container that receives programmatic focus when the menu opens'],
  ['file-editor.css|.code-input', 'code overlay: the visible editor under it carries the focus state'],
  ['skills-ui.css|.skill-sheet-head h2:focus', 'non-interactive heading that receives programmatic focus'],
]);
const FOCUSABLE = ['a', 'button', 'input', 'select', 'summary', 'textarea'];

// 1. Reduced motion: one global block removes every CSS animation and transition (drawer, panels, message-in, toast, sheets).
const styles = readCss('styles.css');
const reduced = styles.indexOf('@media(prefers-reduced-motion:reduce)');
assert.ok(reduced >= 0, 'styles.css must declare the reduced-motion media block');
const block = styles.slice(reduced, styles.indexOf('}}', reduced) + 2);
assert.match(block, /\*,\*::before,\*::after\{animation:none!important;transition:none!important/, 'reduced motion must disable animation and transition everywhere');

// 2. Focus: one ring for every focusable element.
const focusBlock = parseBlocks(styles).find(({ selector }) => selector.startsWith(':is(') && selector.endsWith('):focus-visible'));
assert.ok(focusBlock, 'styles.css must define one :is(...):focus-visible ring');
for (const name of FOCUSABLE) assert.ok(new RegExp(`(^|[(,])${name}(?=[,)])`).test(focusBlock.selector), `focus ring must cover ${name}`);
assert.equal(focusBlock.declarations.get('outline'), '3px solid var(--focus)', 'focus ring width and colour');
assert.equal(focusBlock.declarations.get('outline-offset'), '3px', 'focus ring offset');

// 3. No silent outline removal outside the documented exceptions.
const removed = [];
for (const file of cssFiles()) {
  for (const { selector, declarations } of parseBlocks(readCss(file))) {
    const outline = declarations.get('outline');
    if (outline === undefined || !/^(none|0)$/.test(outline)) continue;
    const key = `${file}|${selector}`;
    if (!OUTLINE_EXCEPTIONS.has(key)) removed.push(key);
  }
}
assert.deepEqual(removed, [], 'outline removal needs a focus state of its own (add to OUTLINE_EXCEPTIONS with a reason)');

// 4. Scroll padding on the chat scroller: top clears the header line, bottom clears the sticky jump button.
const scroller = parseBlocks(cssFiles().map(readCss).join('\n')).filter(({ selector }) => selector === '.chat-scroll');
const padding = new Map(scroller.flatMap(({ declarations }) => [...declarations]));
assert.ok(padding.has('scroll-padding-bottom') && padding.has('scroll-padding-top'), '.chat-scroll needs scroll-padding-top and -bottom');
console.log(`CSS interaction checks passed: reduced motion global, focus ring on ${FOCUSABLE.length} element types, ${OUTLINE_EXCEPTIONS.size} documented outline exceptions, chat scroll padding`);

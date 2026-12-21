// Static guard: no script may hide the main content from assistive technology by setting aria-hidden or inert on a
// container. Only leaf decoration (icons, gutters, grid cells, spacers) and the closed history drawer may use them.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const webDir = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');
const pageFiles = readdirSync(webDir).filter(name => name.endsWith('.js'));
const hidingCall = /setAttribute\(\s*['"](aria-hidden|inert)['"]|\.inert\s*=|\.setAttribute\(\s*['"]role['"]\s*,\s*['"]application['"]/g;
const allowed = {
  'activity-view.js': 'aria-hidden on decorative grid cell and month labels',
  'code-view.js': 'aria-hidden on the line-number gutter and the highlight layer',
  'file-rows.js': 'aria-hidden on glyph marks',
  'message-timeline.js': 'aria-hidden on a spacer',
  'message-diagram.js': 'aria-hidden on SVG label text',
  'navigation-icons.js': 'aria-hidden on icons',
  'file-viewer.js': 'inert on the siblings of the open modal file viewer, released on close',
  'history-drawer.js': 'inert on the closed history drawer only',
};
const found = [];
for (const name of pageFiles) {
  const source = readFileSync(join(webDir, name), 'utf8');
  for (const match of source.matchAll(hidingCall)) {
    const line = source.slice(0, match.index).split('\n').length;
    found.push(`${name}:${line} ${match[0]}`);
  }
}
for (const hit of found) {
  const name = hit.split(':')[0];
  assert.ok(allowed[name], `unexpected aria-hidden/inert use outside the allow-list: ${hit}`);
}
// The page shell itself must never be hidden from the accessibility tree.
const html = readFileSync(join(webDir, 'index.html'), 'utf8');
for (const tag of ['<html', '<body', '<main', 'class="app-header"']) {
  const start = html.indexOf(tag);
  if (start < 0) continue;
  const openTag = html.slice(start, html.indexOf('>', start) + 1);
  assert.doesNotMatch(openTag, /aria-hidden|\binert\b/, `the page shell ${tag} must not be hidden from assistive technology`);
}
// The drawer may be inert only while closed; its open state must clear inert (history-drawer.js show()).
const drawer = readFileSync(join(webDir, 'history-drawer.js'), 'utf8');
assert.match(drawer, /drawer\.inert = false/, 'opening the history drawer must clear inert');
assert.match(drawer, /drawer\.inert = true/, 'closing the history drawer must set inert');
console.log(`A11y hidden-content checks passed: ${found.length} aria-hidden/inert uses, all leaf or closed-drawer; page shell not hidden.`);

// Interactive CSS selectors (button, summary, links, inputs, ARIA roles) must not declare min-height/height below 44 px.
// Values from 24 px up to 44 px need an entry in tools/touch-target-allowlist.json with a reason; below 24 px always fails.
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { cssFiles, parseBlocks, readCss, rootTokens } from './theme_palette_lib.mjs';

const MIN_TARGET = 44;
const FLOOR = 24;
const allowlist = JSON.parse(readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'touch-target-allowlist.json'), 'utf8'));
const INTERACTIVE = /(^|[\s,>+~(:])(button|summary|a|input|select|textarea)(?![\w-])|\[role[~|^$*]?=/;
const HIDDEN = /sr-only|\[hidden\]/;
const toPx = value => {
  const token = /^var\((--[\w-]+)\)$/.exec(value);
  if (token) return toPx(rootTokens().get(token[1]) ?? '');
  if (value === '0') return 0;
  const match = /^(\d*\.?\d+)(px|rem)$/.exec(value);
  return match ? Number(match[1]) * (match[2] === 'rem' ? 16 : 1) : null;
};

const hard = [];
const unlisted = [];
const used = new Set();
for (const file of cssFiles()) {
  for (const { selector, declarations } of parseBlocks(readCss(file))) {
    if (!INTERACTIVE.test(selector) || HIDDEN.test(selector)) continue;
    if (selector.split(',').every(part => /::(before|after)$/.test(part.trim()))) continue; // decorative markers are not targets
    for (const property of ['min-height', 'height']) {
      if (!declarations.has(property)) continue;
      const px = toPx(declarations.get(property));
      if (px === null || px >= MIN_TARGET) continue;
      const key = `${file}|${selector}|${property}:${declarations.get(property)}`;
      if (px < FLOOR) hard.push(`${key} (${px}px is below the ${FLOOR}px floor)`);
      else if (allowlist[key]) used.add(key);
      else unlisted.push(`${key} (${px}px, needs 44px or an allowlist reason)`);
    }
  }
}
const stale = Object.keys(allowlist).filter(key => !used.has(key) && !hard.some(line => line.startsWith(key)));
const failures = [...hard, ...unlisted];
if (failures.length) {
  console.error(`Touch targets below ${MIN_TARGET}px:\n${failures.join('\n')}`);
  process.exit(1);
}
if (stale.length) console.log(`Note: allowlist entries no longer used (remove them):\n${stale.join('\n')}`);
console.log(`Touch targets passed: interactive selectors >= ${MIN_TARGET}px, ${used.size} documented exceptions`);

// Theme token set, value format, contrast per theme and no hard-coded colors outside the token files.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { THEMES } from '../web/theme.js';
import { ALPHA_TOKENS, REQUIRED_TOKENS, contrast, cssFiles, hardCodedColors, parseBlocks, readCss, themeDeclarations, tokens, webDir } from './theme_palette_lib.mjs';

const themes = themeDeclarations([...parseBlocks(readCss('palette.css')), ...parseBlocks(readCss('themes.css'))]);
const expected = THEMES.map(theme => theme.id);
assert.deepEqual([...themes.keys()].sort(), [...expected].sort(), 'CSS themes must match THEMES in web/theme.js');
const required = [...REQUIRED_TOKENS].sort();
const byId = new Map();
for (const theme of THEMES) {
  const values = tokens(themes.get(theme.id));
  assert.deepEqual([...values.keys()].sort(), required, `${theme.id}: token set must be exactly the required set`);
  for (const [name, value] of values) {
    if (ALPHA_TOKENS.has(name)) assert.ok(value.length > 0, `${theme.id}: ${name} is empty`);
    else assert.match(value, /^#[0-9a-f]{6}$/i, `${theme.id}: --${name} must be a 6-digit hex color, got ${value}`);
  }
  const scheme = themes.get(theme.id).get('color-scheme'); // System is the OS-dark block
  assert.equal(scheme, (theme.dark ?? true) ? 'dark' : 'light', `${theme.id}: color-scheme`);
  byId.set(theme.id, values);
}
// System must reuse the dark block exactly, so the OS-following choice has the same look as the Dark theme.
assert.deepEqual([...tokens(themes.get('system'))], [...tokens(themes.get('dark'))], 'System dark block must equal Dark');
// Component CSS and inline JS may not carry colors; only token files and the QR code (black on white by design) may.
for (const name of cssFiles().filter(file => !['palette.css', 'themes.css'].includes(file))) {
  assert.deepEqual(hardCodedColors(readFileSync(join(webDir, name), 'utf8')), [], `${name}: hard-coded color in declarations`);
}
const jsAllowed = new Set(['qr-view.js']);
for (const name of readdirSync(webDir).filter(file => file.endsWith('.js') && !jsAllowed.has(file))) {
  const hits = readFileSync(join(webDir, name), 'utf8').match(/(['"`])#(?:[0-9a-fA-F]{3}){1,2}\1/g) ?? [];
  assert.deepEqual(hits, [], `${name}: hard-coded color literal`);
}
// Contrast: body text must reach 4.5:1 in every theme and 7:1 in High contrast (WCAG AAA).
const TEXT_PAIRS = [['text', 'bg'], ['text', 'panel'], ['text', 'soft'], ['text', 'accent-soft'], ['text', 'copper-soft'],
  ['text', 'lime-soft'], ['selection-text', 'selection'], ['muted', 'bg'], ['muted', 'panel'], ['muted', 'soft'],
  ['accent', 'bg'], ['accent', 'panel'], ['accent', 'soft'], ['accent', 'accent-soft'], ['on-accent', 'accent'],
  ['green', 'panel'], ['green', 'soft'], ['copper', 'panel'], ['copper', 'soft'], ['copper', 'copper-soft'],
  ['lime', 'panel'], ['lime', 'soft'], ['amber', 'panel'], ['amber', 'soft'], ['error', 'bg'], ['error', 'panel'],
  ['error', 'soft'], ['avatar', 'panel'], ['avatar', 'avatar-bg'], ['math-ink', 'bg'], ['math-ink', 'panel'],
  ['panel', 'text']];
const rgbDistance = (first, second) => Math.hypot(...[1, 3, 5].map(index =>
  parseInt(first.slice(index, index + 2), 16) - parseInt(second.slice(index, index + 2), 16)));
const report = [];
const failures = [];
for (const [id, values] of byId) {
  const minimum = id === 'contrast' ? 7 : 4.5;
  for (const [foreground, background] of TEXT_PAIRS) {
    const ratio = contrast(values.get(foreground), values.get(background));
    report.push({ id, pair: `${foreground} on ${background}`, ratio });
    if (ratio < minimum) failures.push(`${id}: ${foreground} on ${background} is ${ratio.toFixed(2)}:1, needs ${minimum}:1`);
  }
  // Chart series are non-text graphics (WCAG 1.4.11): 3:1 against the panel, and each pair must stay visibly distinct.
  const series = Array.from({ length: 8 }, (_, index) => values.get(`series-${index}`));
  series.forEach((color, index) => {
    const ratio = contrast(color, values.get('panel'));
    report.push({ id, pair: `series-${index} on panel`, ratio });
    if (ratio < 3) failures.push(`${id}: series-${index} on panel is ${ratio.toFixed(2)}:1, needs 3:1`);
  });
  series.forEach((first, i) => series.slice(i + 1).forEach((second, offset) => {
    const distance = rgbDistance(first, second);
    if (distance < 30) failures.push(`${id}: series-${i} and series-${i + offset + 1} are too close (${distance.toFixed(0)} RGB units, needs 30)`);
  }));
  // Control borders and focus rings are non-text graphics (WCAG 1.4.11) on every surface a control can sit on.
  const CONTROL_SURFACES = ['bg', 'panel', 'soft'];
  for (const [label, token] of [['control line', 'control-line'], ['focus ring', 'focus']]) {
    for (const surface of CONTROL_SURFACES) {
      const ratio = contrast(values.get(token), values.get(surface));
      report.push({ id, pair: `${token} on ${surface}`, ratio });
      if (ratio < 3) failures.push(`${id}: ${label} (--${token}) on ${surface} is ${ratio.toFixed(2)}:1, needs 3:1`);
    }
  }
}
assert.deepEqual(failures, [], 'contrast failures');
export const contrastReport = report;
console.log(`Theme tokens passed: ${byId.size} themes, ${required.length} tokens each, ${report.length} contrast pairs, no hard-coded colors outside token files`);

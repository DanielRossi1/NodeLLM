// Shared parser and WCAG contrast helpers for the theme checks. Reads web/palette.css and web/themes.css as text.
import { readFileSync, readdirSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

export const webDir = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');
export const REQUIRED_TOKENS = ['bg', 'panel', 'soft', 'text', 'muted', 'line', 'accent', 'accent-soft', 'on-accent',
  'green', 'rec', 'copper', 'copper-soft', 'lime', 'lime-soft', 'error', 'amber', 'avatar', 'avatar-bg', 'focus', 'control-line', 'selection',
  'selection-text', 'math-ink', 'shadow', 'backdrop', 'menu-backdrop', 'menu-shadow', 'inset-shadow', 'preview-canvas',
  ...Array.from({ length: 8 }, (_, index) => `series-${index}`)];
/** Alpha-capable values (box-shadow, scrims); every other token is an opaque 6-digit hex color. */
export const ALPHA_TOKENS = new Set(['shadow', 'backdrop', 'menu-backdrop', 'menu-shadow', 'inset-shadow']);

const stripComments = css => css.replace(/\/\*[\s\S]*?\*\//g, '');
/** Innermost { selector { declarations } } pairs; @media preludes are ignored as selectors. */
export function parseBlocks(css) {
  return [...stripComments(css).matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .map(match => ({ selector: match[1].trim(), declarations: parseDeclarations(match[2]) }));
}
function parseDeclarations(body) {
  const declarations = new Map();
  for (const item of body.split(/;(?![^(]*\))/)) {
    const index = item.indexOf(':');
    if (index < 0) continue;
    const name = item.slice(0, index).trim();
    const value = item.slice(index + 1).trim();
    if (name) declarations.set(name, value);
  }
  return declarations;
}
/** Maps each theme id (light, dark, midnight, ..., and system from the media block) to its declarations. */
export function themeDeclarations(blocks) {
  const themes = new Map();
  for (const { selector, declarations } of blocks) {
    const ids = selector.includes(':not([data-theme])') ? ['system'] : [...selector.matchAll(/data-theme=(\w+)/g)].map(match => match[1]);
    for (const id of ids) {
      const merged = themes.get(id) ?? new Map();
      for (const [name, value] of declarations) merged.set(name, value);
      themes.set(id, merged);
    }
  }
  return themes;
}
export function readCss(name) { return readFileSync(join(webDir, name), 'utf8'); }
/** Declarations of every plain :root block in ui-spacing.css: the named type, radius, touch and spacing scale. */
export function rootTokens() {
  return new Map(parseBlocks(readCss('ui-spacing.css')).filter(({ selector }) => selector === ':root')
    .flatMap(({ declarations }) => [...declarations]));
}
export function tokens(declarations) {
  return new Map([...declarations].filter(([name]) => name.startsWith('--')).map(([name, value]) => [name.slice(2), value]));
}
const channel = hex => { const value = parseInt(hex, 16) / 255; return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4; };
export function luminance(hex) {
  const [r, g, b] = [1, 3, 5].map(index => channel(hex.slice(index, index + 2)));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
export function contrast(first, second) {
  const [light, dark] = [luminance(first), luminance(second)].sort((a, b) => b - a);
  return (light + 0.05) / (dark + 0.05);
}
/** Hard-coded colors in declarations only (selectors such as #id are ignored). */
export function hardCodedColors(css) {
  const pattern = /#[0-9a-fA-F]{3,8}\b|\b(?:rgb|rgba|hsl|hsla)\(|(?<![-\w])(?:white|black)(?![-\w])/g;
  return parseBlocks(css).flatMap(({ selector, declarations }) => [...declarations]
    .filter(([name]) => !name.startsWith('--')).flatMap(([name, value]) => (value.match(pattern) ?? []).map(hit => `${selector} { ${name}: ${hit} }`)));
}
export function cssFiles() { return readdirSync(webDir).filter(name => name.endsWith('.css')); }

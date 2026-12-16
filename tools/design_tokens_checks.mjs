// Named type and radius scales (web/ui-spacing.css :root) and shadow tokens. A new off-scale literal fails;
// literals already in the source are listed in tools/design-token-baseline.json, which may only shrink.
// Regenerate the baseline after an intentional cleanup with: node tools/design_tokens_checks.mjs --write-baseline
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { cssFiles, parseBlocks, readCss, rootTokens } from './theme_palette_lib.mjs';

const toolsDir = dirname(fileURLToPath(import.meta.url));
const baselinePath = join(toolsDir, 'design-token-baseline.json');
const LITERAL = /(?<![\w.-])(\d*\.?\d+)(px|rem)\b/g;

/** Scale values in px for every --<prefix>* token declared in the :root blocks of ui-spacing.css. */
function scaleValues(prefix) {
  const values = new Set([0]);
  for (const [name, value] of rootTokens()) {
    if (!name.startsWith(`--${prefix}-`)) continue;
    const match = /^(\d+(?:\.\d+)?)px$/.exec(value);
    if (!match) throw new Error(`--${name} must be a px value in ui-spacing.css, got ${value}`);
    values.add(Number(match[1]));
  }
  return values;
}
const SCALES = { 'font-size': scaleValues('text'), radius: scaleValues('radius') };
/** Shadows reference the theme shadow tokens (var(--shadow), var(--menu-shadow), var(--inset-shadow)); raw px offsets are literals. */
const scaleFor = name => {
  if (name === 'font-size') return SCALES['font-size'];
  if (name.endsWith('radius')) return SCALES.radius;
  if (name === 'box-shadow') return new Set([0]);
  return null;
};

/** Off-scale literal occurrences as "file|property|literal" keys with counts. */
export function offScaleLiterals() {
  const counts = new Map();
  for (const file of cssFiles()) {
    for (const { declarations } of parseBlocks(readCss(file))) {
      for (const [name, value] of declarations) {
        const scale = scaleFor(name);
        if (!scale) continue;
        for (const [literal, number, unit] of value.matchAll(LITERAL)) {
          if (unit === 'px' && scale.has(Number(number))) continue;
          const key = `${file}|${name}|${literal}`;
          counts.set(key, (counts.get(key) ?? 0) + 1);
        }
      }
    }
  }
  return counts;
}

const sorted = counts => Object.fromEntries([...counts].sort(([a], [b]) => a.localeCompare(b)));
if (process.argv.includes('--write-baseline')) {
  writeFileSync(baselinePath, `${JSON.stringify(sorted(offScaleLiterals()), null, 2)}\n`);
  console.log(`Wrote ${baselinePath}`);
} else {
  const baseline = existsSync(baselinePath) ? JSON.parse(readFileSync(baselinePath, 'utf8')) : {};
  const current = offScaleLiterals();
  const grown = [...current].filter(([key, count]) => count > (baseline[key] ?? 0))
    .map(([key, count]) => `${key} x${count} (baseline ${baseline[key] ?? 0})`);
  if (grown.length) {
    console.error(`New off-scale font-size/radius/box-shadow literals. Use the named scale in web/ui-spacing.css:\n${grown.join('\n')}`);
    process.exit(1);
  }
  const shrunk = Object.keys(baseline).filter(key => (current.get(key) ?? 0) < baseline[key]).length;
  console.log(`Design token scale passed: ${current.size} grandfathered off-scale keys, none grew${shrunk ? `; ${shrunk} shrank, run --write-baseline to lock` : ''}`);
}

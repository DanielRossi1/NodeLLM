// Every module, stylesheet or font referenced by a served web file must have an explicit route.
// Regression: work-layout.js was imported by work-ui.js but not routed, so app.js failed with a 404.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, posix } from 'node:path';

const root = new URL('..', import.meta.url).pathname, web = join(root, 'web');
const kotlin = name => readFileSync(join(root, 'gateway/src/main/kotlin/nodellm/gateway', name), 'utf8');

export function routes(webAssets, mathAssets) {
  const served = new Set([...webAssets.matchAll(/"\/([^"]+)" to "/g)].map(match => match[1]));
  const list = mathAssets.slice(mathAssets.indexOf('listOf('), mathAssets.indexOf(')', mathAssets.indexOf('listOf(')));
  for (const match of list.matchAll(/"([^"]+)"/g)) served.add(match[1]);
  return served;
}

const patterns = {
  js: [/\bfrom\s*['"]([^'"]+)['"]/g, /\bimport\s*\(\s*['"]([^'"]+)['"]\s*\)/g, /^\s*import\s*['"]([^'"]+)['"]/gm,
    /\bimport\(\s*['"]https:\/\/nodellm\.local\/([^'"]+)['"]/g],
  css: [/@import\s+url\(\s*['"]?([^'")]+)['"]?\s*\)/g, /\burl\(\s*['"]?([^'")]+)['"]?\s*\)/g],
  html: [/\b(?:src|href)="([^"]+)"/g],
};

/** Returns "referrer -> target" for each local reference without a route. */
export function missing(served, sources) {
  const result = [];
  for (const [path, text] of Object.entries(sources)) {
    const kind = path.split('.').pop();
    for (const pattern of patterns[kind] || []) for (const [, raw] of text.matchAll(pattern)) {
      if (/^(data:|https?:|#|mailto:)/.test(raw) && !raw.startsWith('https://nodellm.local/')) continue;
      const clean = raw.replace('https://nodellm.local/', '/').split(/[?#]/)[0];
      const target = clean.startsWith('/') ? clean.slice(1) : posix.normalize(posix.join(posix.dirname(path), clean));
      if (target && !served.has(target)) result.push(`${path} -> ${target}`);
    }
  }
  return result;
}

function servedSources(served) {
  const sources = {};
  for (const path of served) {
    if (!/\.(js|css|html)$/.test(path) || path.endsWith('.min.js')) continue;
    const file = join(web, path);
    if (statSync(file, { throwIfNoEntry: false })?.isFile()) sources[path] = readFileSync(file, 'utf8');
  }
  return sources;
}

const served = routes(kotlin('WebAssets.kt'), kotlin('MathAssets.kt'));
assert.ok(served.has('index.html') && served.has('message-math.js'), 'route parser must see both route tables');
const fixture = { 'work-ui.js': "import * as layout from './work-layout.js';\nimport('./chat.js');",
  'styles.css': "@import url('/work.css');", 'index.html': '<script src="/app.js" type="module"></script>' };
const partial = new Set(['work-ui.js', 'chat.js', 'work.css', 'app.js']);
assert.deepEqual(missing(partial, fixture), ['work-ui.js -> work-layout.js'], 'an unrouted import must be reported');
assert.deepEqual(missing(new Set([...partial, 'work-layout.js']), fixture), []);
const unrouted = readdirSync(web).filter(name => name.endsWith('.js') && !served.has(name));
assert.deepEqual(missing(served, servedSources(served)), [], 'every referenced web asset needs a route');
assert.deepEqual(unrouted, [], 'every top-level web module needs a route');
console.log('Asset import checks passed: routed imports, stylesheets, fonts and top-level modules');

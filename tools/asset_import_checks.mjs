// Every module, stylesheet or font referenced by a served web file must have an explicit route.
// Regression: work-layout.js was imported by work-ui.js but not routed, so app.js failed with a 404.
// Regression: image-params.js and image-back-to-text.js were imported by image-chat.js but not routed,
// which broke the whole module graph (the app failed to load on the phone and in the LAN browser).
// Orphan rule: every top-level web module must be referenced by another web file, or it is dead code.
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

/** Returns every local reference as { from, target }, where target is a path relative to web/. */
export function references(sources) {
  const result = [];
  for (const [path, text] of Object.entries(sources)) {
    const kind = path.split('.').pop();
    for (const pattern of patterns[kind] || []) for (const [, raw] of text.matchAll(pattern)) {
      if (/^(data:|https?:|#|mailto:)/.test(raw) && !raw.startsWith('https://nodellm.local/')) continue;
      const clean = raw.replace('https://nodellm.local/', '/').split(/[?#]/)[0];
      const target = clean.startsWith('/') ? clean.slice(1) : posix.normalize(posix.join(posix.dirname(path), clean));
      if (target) result.push({ from: path, target });
    }
  }
  return result;
}

/** Returns "referrer -> target" for each local reference without a route. */
export function missing(served, sources) {
  return references(sources).filter(({ target }) => !served.has(target)).map(({ from, target }) => `${from} -> ${target}`);
}

/** Top-level modules that no other web file (or index.html) references. */
export function orphans(modules, sources) {
  const referenced = new Set(references(sources).filter(({ from, target }) => from !== target).map(({ target }) => target));
  return modules.filter(name => !referenced.has(name));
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

/** Every top-level file in web/ that a browser may load: modules, stylesheets and HTML entries. */
function topLevelSources() {
  const sources = {};
  for (const name of readdirSync(web)) if (/\.(js|css|html)$/.test(name)) sources[name] = readFileSync(join(web, name), 'utf8');
  return sources;
}

const served = routes(kotlin('WebAssets.kt'), kotlin('MathAssets.kt'));
assert.ok(served.has('index.html') && served.has('message-math.js'), 'route parser must see both route tables');
const fixture = { 'work-ui.js': "import * as layout from './work-layout.js';\nimport('./chat.js');",
  'styles.css': "@import url('/work.css');", 'index.html': '<script src="/app.js" type="module"></script>' };
const partial = new Set(['work-ui.js', 'chat.js', 'work.css', 'app.js']);
assert.deepEqual(missing(partial, fixture), ['work-ui.js -> work-layout.js'], 'an unrouted import must be reported');
assert.deepEqual(missing(new Set([...partial, 'work-layout.js']), fixture), []);
const orphanFixture = { 'index.html': '<script src="/app.js"></script>', 'app.js': "import './used.js';", 'used.js': '', 'dead.js': '' };
assert.deepEqual(orphans(['app.js', 'used.js', 'dead.js'], orphanFixture), ['dead.js'], 'an unimported module must be reported as an orphan');
const unrouted = readdirSync(web).filter(name => name.endsWith('.js') && !served.has(name));
assert.deepEqual(missing(served, servedSources(served)), [], 'every referenced web asset needs a route');
assert.deepEqual(unrouted, [], 'every top-level web module needs a route');
const sources = topLevelSources();
// AudioWorklet modules are loaded by URL (addModule), not imported; each one is named here with the loader that uses it.
const LOADED_BY_URL = new Map([['voice-capture-worklet.js', 'voice-capture.js']]);
for (const [name, loaderName] of LOADED_BY_URL) assert.ok(sources[loaderName]?.includes(`'/${name}'`), `${name} must be loaded by ${loaderName}`);
assert.deepEqual(orphans(Object.keys(sources).filter(name => name.endsWith('.js') && !LOADED_BY_URL.has(name)), sources), [], 'every top-level web module must be imported or loaded by a page');
console.log('Asset import checks passed: routed imports, stylesheets, fonts, top-level modules and no orphan modules');

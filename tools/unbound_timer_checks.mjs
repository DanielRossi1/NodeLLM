import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { pushUpdates } from '../web/job-session.js';

// Regression: Chromium throws "Illegal invocation" when a timer function is called with a foreign `this` (clock.set(...)).
const real = { set: globalThis.setTimeout, clear: globalThis.clearTimeout };
const strict = original => function (...args) {
  if (this !== undefined && this !== globalThis) throw new TypeError('Illegal invocation');
  return original(...args);
};
globalThis.setTimeout = strict(real.set); globalThis.clearTimeout = strict(real.clear);
try {
  const seen = [];
  const session = pushUpdates(async () => ({}), update => seen.push(update.output));
  session.receive({ state: 'RUNNING', text: 'a' });
  session.receive({ state: 'RUNNING', text: 'b' }); // coalesced: arms the default clock's timer
  await new Promise(resolve => real.set(resolve, 300));
  await session.settled();
  assert.deepEqual(seen.at(-1), 'ab');
} finally { globalThis.setTimeout = real.set; globalThis.clearTimeout = real.clear; }

// No object member may hold a bare timer or fetch (it would be called with the object as `this`).
const pattern = /\b\w+\s*:\s*(?:globalThis\.|window\.)?(?:setTimeout|clearTimeout|setInterval|clearInterval|requestAnimationFrame|cancelAnimationFrame|fetch)\s*[,}]/;
for (const file of readdirSync(new URL('../web/', import.meta.url)).filter(name => name.endsWith('.js'))) {
  const line = readFileSync(new URL(`../web/${file}`, import.meta.url), 'utf8').split('\n').find(text => pattern.test(text));
  assert.equal(line, undefined, `${file}: unbound timer in an object: ${line}`);
}
console.log('Unbound timer checks passed');

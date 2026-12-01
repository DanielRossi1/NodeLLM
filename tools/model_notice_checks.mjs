// Regression (17 October, phone): "Download started…" stayed under a paused or finished download.
import assert from 'node:assert/strict';
globalThis.document = { createElement: () => ({}) };
const timers = []; globalThis.setTimeout = (fn, ms) => { timers.push([fn, ms]); return timers.length; };
const { notice } = await import('../web/model-library.js');
const node = { textContent: '' };
notice(node, 'Download started.'); assert.equal(node.textContent, 'Download started.');
timers.shift()[0](); assert.equal(node.textContent, '', 'the notice clears itself');
notice(node, 'Download started.'); node.textContent = 'Searching…'; timers.shift()[0]();
assert.equal(node.textContent, 'Searching…', 'a newer message is never cleared');
console.log('Model notice checks passed: transient download notice, newer messages preserved');

// Regression (22 November): a failing status section must not blank the others or throw out of render.
import assert from 'node:assert/strict';
const made = tag => ({ tag, textContent: '', hidden: false, title: '', className: '', dataset: {}, attributes: {}, children: [],
  setAttribute(name, value) { this.attributes[name] = String(value); }, replaceChildren(...nodes) { this.children = [...nodes]; },
  append(...nodes) { this.children.push(...nodes); }, remove() {} });
const elements = new Map();
for (const id of ['battery-temperature', 'battery-level', 'battery-fill', 'resource-cpu', 'cpu-count', 'cpu-grid', 'cpu-note', 'cpu-threads',
  'cpu-temperature', 'resource-ram', 'resource-rss', 'resource-storage', 'ram-meter', 'storage-meter', 'status-thermal', 'temperature-list',
  'status-hardware-error']) elements.set(id, made('div'));
const root = { querySelector: selector => elements.get(selector.slice(1)) ?? null };
globalThis.document = { createElement: made };
const hardware = await import('../web/status-hardware.js');
const original = console.error; const logged = []; console.error = (...args) => logged.push(args);
try {
  hardware.render(root, {});
  hardware.render(root, { cpuCores: 5, ramAvailableBytes: 2 ** 30, ramTotalBytes: 4 * 2 ** 30, storageFreeBytes: 2 ** 30, storageTotalBytes: 8 * 2 ** 30 });
} finally { console.error = original; }
assert.equal(elements.get('resource-ram').textContent, '1.0 GiB / 4.0 GiB', 'memory still renders after the CPU section fails');
assert.equal(elements.get('status-hardware-error').hidden, false);
assert.match(elements.get('status-hardware-error').textContent, /cpu/);
assert.equal(logged.length >= 1, true, 'the failure is logged');
console.log('Status hardware checks passed: a failing section is named and the other sections still render');

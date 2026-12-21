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
// Sysfs thermal zones arrive with a category from the Kotlin classifier (the raw zone type is only the name): CPU zones
// summarise as a range even when the Android hardware sensor is restricted, and other roles stay out of the CPU line.
hardware.render(root, { temperatures: [
  { id: 'battery', available: true, celsius: 31.2 },
  { id: 'cpu', category: 'CPU', available: false, celsius: null, reason: 'Android restricts this sensor to privileged services' },
  { id: 'thermal_zone19', name: 'cpu-0-0-step', category: 'CPU', available: true, celsius: 75.2, source: 'Linux thermal' },
  { id: 'thermal_zone20', name: 'mtktscpu', category: 'CPU', available: true, celsius: 78.3, source: 'Linux thermal' },
  { id: 'thermal_zone21', name: 'big_cluster', category: 'CPU', available: true, celsius: 81.4, source: 'Linux thermal' },
  { id: 'thermal_zone22', name: 'soc_thermal', category: 'CPU', available: true, celsius: 85.3, source: 'Linux thermal' },
  { id: 'thermal_zone9', name: 'gpu-0-step', category: 'GPU', available: true, celsius: 60.0, source: 'Linux thermal' },
] });
assert.match(elements.get('cpu-temperature').textContent, /75\.2–85\.3 °C \(4 sensors\)/, 'sysfs CPU zones show as a range instead of Unavailable');
assert.equal(elements.get('cpu-temperature').title, 'Linux thermal', 'the live source explains the reading');
assert.equal(elements.get('temperature-list').children.length, 1, 'CPU zones move to the CPU line; the GPU zone stays in Other sensors');
// No readable CPU zone: the page names the honest reason instead of a bare Unavailable.
hardware.render(root, { temperatures: [
  { id: 'cpu', category: 'CPU', available: false, celsius: null, reason: 'Android restricts this sensor to privileged services' },
  { id: 'cpu-thermal', category: 'CPU', available: false, celsius: null, source: 'Linux thermal', reason: 'Android denies the app read access to the thermal zone files' },
  { id: 'thermal_zone9', name: 'gpu-0-step', category: 'GPU', available: true, celsius: 60.0, source: 'Linux thermal' },
] });
assert.equal(elements.get('cpu-temperature').textContent, 'CPU temperature: Unavailable — Android restricts this sensor to privileged services; Android denies the app read access to the thermal zone files');
assert.equal(elements.get('temperature-list').children.length, 1, 'a GPU zone is not a CPU reading when the CPU is unavailable');
// Voice (TTS) row: unloaded with its name, loaded with the labelled figure, absent without a selection.
assert.equal(hardware.voiceComponent(null), null); assert.equal(hardware.voiceComponent({ activeId: null, loaded: false }), null);
assert.equal(hardware.voiceComponent({ activeId: 'a', activeName: 'Supertonic 3 (int8)', loaded: false, residentBytes: null }), 'Supertonic 3 (int8) · Unloaded (loads on demand)');
assert.equal(hardware.voiceComponent({ activeId: 'a', activeName: 'Supertonic 3 (int8)', loaded: true, residentBytes: 312475648, basis: 'estimate' }), 'Supertonic 3 (int8) · Loaded · 298 MiB (estimate)');
assert.equal(hardware.voiceComponent({ activeId: 'a', loaded: true, residentBytes: 1 << 28, basis: 'measured' }), 'a · Loaded · 256 MiB (measured)');
elements.set('resource-voice-row', made('div')); elements.set('resource-voice', made('strong'));
hardware.render(root, { temperatures: [], voiceModel: { activeId: 'a', activeName: 'Supertonic 3 (int8)', loaded: true, residentBytes: 312475648, basis: 'estimate' } });
assert.equal(elements.get('resource-voice').textContent, 'Supertonic 3 (int8) · Loaded · 298 MiB (estimate)'); assert.equal(elements.get('resource-voice-row').hidden, false);
assert.doesNotMatch(hardware.voiceComponent({ activeId: 'a', loaded: true, residentBytes: 1 << 28, basis: 'measured' }), /\.0/, 'a whole MiB figure has no .0');
hardware.render(root, { temperatures: [] });
assert.equal(elements.get('resource-voice-row').hidden, true);
console.log('Status hardware checks passed: a failing section is named and the other sections still render');

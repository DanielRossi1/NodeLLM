// Administration "Inference device" (docs/inference-device.md): panel, GPU gating and measured speeds, on a minimal fake DOM.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { markup as settings, sections } from '../web/node-settings.js';
import * as device from '../web/inference-device.js';

assert.equal(sections.device, 'Inference device');
const html = settings();
assert.match(html, /data-node-panel="device"/);
assert.match(html, /data-device="cpu"[^>]*>CPU<\/button><button[^>]*data-device="gpu"[^>]*>GPU<\/button>/);
assert.match(html, /id="device-selftest"/);

const elements = new Map();
const make = id => ({ id, textContent: '', disabled: false, children: [], attrs: {}, replaceChildren() { this.children = []; }, append(c) { this.children.push(c); }, setAttribute(k, v) { this.attrs[k] = v; } });
const buttons = ['cpu', 'gpu'].map(value => ({ ...make(value), dataset: { device: value } }));
globalThis.document = {
  getElementById: id => { if (!elements.has(id)) elements.set(id, make(id)); return elements.get(id); },
  querySelectorAll: selector => selector === '[data-device]' ? buttons : [],
  createElement: () => make('p'),
};
const calls = [];
const paint = device.bind((...call) => calls.push(call));
buttons[1].onclick(); buttons[0].onclick();
document.getElementById('device-selftest').onclick();
assert.deepEqual(calls.map(call => [call[0], call[1], call[2]]), [['PUT', '/api/admin/inference-device', { device: 'gpu' }], ['PUT', '/api/admin/inference-device', { device: 'cpu' }], ['POST', '/api/admin/inference-device/selftest', {}]]);

const base = { selected: 'CPU', active: 'CPU', fallbackReason: null, gpuAvailable: true, gpuDevice: 'Adreno', gpuDriver: 'E031.38', canSelectGpu: false, gpuBlockedReason: 'Run the GPU self-test first.', selfTestRunning: false, selfTest: null };
paint({ runtimeReady: true, inferenceDevice: base });
assert.equal(buttons[1].disabled, true, 'GPU stays disabled until the self-test passes');
assert.equal(buttons[0].attrs['aria-pressed'], 'true');
assert.equal(document.getElementById('device-blocked').textContent, 'Run the GPU self-test first.');
assert.equal(document.getElementById('device-selftest').disabled, false);
assert.match(document.getElementById('device-gpu').textContent, /Adreno.*E031\.38/);

paint({ runtimeReady: true, inferenceDevice: { ...base, canSelectGpu: true, gpuBlockedReason: null, selfTest: { passed: true, reason: null, cpuPrefillTps: 90, gpuPrefillTps: 41.4, cpuDecodeTps: 11.96, gpuDecodeTps: 8.5, agreeingTokens: 32, decodeTokens: 32, maxLogitDiff: 0.31 } } });
assert.equal(buttons[1].disabled, false);
const text = document.getElementById('device-results').children.map(child => child.textContent).join('\n');
assert.match(text, /passed/); assert.match(text, /CPU 90\.0 tokens\/s, GPU 41\.4 tokens\/s/); assert.match(text, /CPU 12\.0 tokens\/s, GPU 8\.5 tokens\/s/); assert.match(text, /32 of 32/);

paint({ runtimeReady: true, inferenceDevice: { ...base, selected: 'GPU', active: 'CPU', fallbackReason: 'The GPU load failed (x); the CPU is used.', canSelectGpu: false, selfTest: { passed: false, reason: 'the first token differs between CPU and GPU', cpuPrefillTps: 0, gpuPrefillTps: 0, cpuDecodeTps: 0, gpuDecodeTps: 0, agreeingTokens: 0, decodeTokens: 0, maxLogitDiff: 0 } } });
assert.equal(buttons[1].disabled, false, 'a selected GPU can always be switched back to CPU and stays pressed');
assert.equal(buttons[1].attrs['aria-pressed'], 'true');
assert.match(document.getElementById('device-active').textContent, /Running on the CPU now\. The GPU load failed/);
assert.match(document.getElementById('device-results').children[0].textContent, /failed: the first token differs/);
paint({ runtimeReady: false, inferenceDevice: { ...base, gpuAvailable: false, gpuReason: 'This phone has no OpenCL driver.' } });
assert.equal(document.getElementById('device-selftest').disabled, true);
assert.equal(document.getElementById('device-gpu').textContent, 'This phone has no OpenCL driver.');
assert.equal(document.getElementById('device-active').textContent, 'No model is loaded.');

const state = readFileSync(new URL('../web/node-settings-state.js', import.meta.url), 'utf8');
assert.match(state, /paintDevice\(state\)/, 'the panel repaints on every refresh');
console.log('Inference device checks passed: gating, buttons, measured speeds, fallback and unavailable states');

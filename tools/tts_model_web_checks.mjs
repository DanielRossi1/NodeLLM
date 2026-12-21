// Text-to-speech packages in the Models page: filter and counts, license gate, download card, voice controls, removal and engine status. Backend mocked from the contract.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
class Element {
  children = []; attributes = {}; dataset = {}; hidden = false; disabled = false; textContent = ''; className = ''; value = ''; checked = false;
  constructor(tag) { this.tagName = tag; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attributes[name] = String(value); }
  removeAttribute(name) { delete this.attributes[name]; delete this[name]; }
}
globalThis.document = { createElement: tag => new Element(tag) };
globalThis.window = { dispatchEvent() {} }; globalThis.CustomEvent = class { constructor(type) { this.type = type; } };
const { KIND_FILTERS, filterCount, inFilter } = await import('../web/model-kind.js');
const tts = await import('../web/model-tts.js');

const walk = (node, visit) => { visit(node); (node.children ?? []).forEach(child => walk(child, visit)); };
const all = (root, test) => { const found = []; walk(root, node => { if (test(node)) found.push(node); }); return found; };
const button = (root, label) => all(root, node => node.tagName === 'button' && node.textContent === label)[0];
const text = root => all(root, node => node.textContent).map(node => node.textContent).join('\n');
const voices = [{ id: 0, name: 'F1' }, { id: 1, name: 'M1' }];
const pkg = (extra = {}) => ({ id: 'supertonic-3-int8', name: 'Supertonic 3 (int8)', family: 'supertonic', languages: ['en', 'it', 'de'], defaultLanguage: 'it', sampleRate: 44100, voices,
  bytes: 145300000, license: { id: 'openrail-m', name: 'BigScience OpenRAIL-M', notice: 'Line one.\nLine two: no impersonation.' },
  syntheticNotice: 'Audio from this voice is machine generated.', installed: null, active: false, ...extra });
const idle = { state: 'IDLE', package: null, file: null, received: 0, total: 0, error: null, notice: null, failedAttempts: 0 };
const library = (extra = {}) => ({ packages: [pkg()], active: null, download: idle, status: { available: false, code: 'NO_MODEL', reason: null, model: null }, ...extra });
const calls = []; let fail = null;
const send = async (path, body, method = 'POST', options) => { calls.push({ path, body, method, options }); if (fail) throw new Error(fail); return {}; };
const confirmations = []; let confirmAnswer = true;
const confirm = async options => { confirmations.push(options); return confirmAnswer; };
const draw = (data, extra = {}) => { const root = new Element('div'); tts.render(root, data, { send, confirm, ...extra }); return root; };

// Filter: its own key and label source, counts include catalog packages, never listed under other kinds.
assert.ok(KIND_FILTERS.includes('tts'));
const models = [{ id: 'a', descriptor: { architecture: 'llama' } }, { id: 'b', descriptor: { architecture: 'whisper', speech: { multilingual: true } } }];
assert.equal(filterCount(models, 'tts', [pkg(), pkg({ id: 'x' })]), 2);
assert.equal(filterCount(models, 'all', [pkg()]), 3);
assert.equal(filterCount(models, 'text', [pkg()]), 1);
assert.equal(filterCount(models, 'speech', [pkg()]), 1);
assert.equal(filterCount(models, 'all'), 2, 'two-argument callers keep working');
assert.equal(inFilter(models[0], 'tts'), false);
assert.equal(inFilter(models[1], 'tts'), false);
const pages = readFileSync(new URL('../web/workspace-pages.js', import.meta.url), 'utf8');
assert.match(pages, /data-kind-filter="tts"[^>]*>Text to speech<\/button>/);
assert.match(pages, /id="tts-models"/);

// Languages: names, Italian first.
assert.deepEqual(tts.languageList(['en', 'it', 'de']).slice(0, 1), ['Italian']);
assert.equal(tts.languageList(['en', 'it', 'de']).length, 3);

// Card and license gate.
let root = draw(library());
const body = text(root);
assert.match(body, /Supertonic 3 \(int8\)/); assert.match(body, /Languages: Italian, /); assert.match(body, /Voices: F1, M1/);
assert.match(body, /138\.6 MiB/); assert.match(body, /Supertonic family/); assert.match(body, /Not installed/);
assert.match(body, /License: BigScience OpenRAIL-M/); assert.match(body, /Line two: no impersonation\./); assert.match(body, /machine generated/);
assert.match(body, /No voice model is in use/);
const download = button(root, 'Download'), check = all(root, node => node.type === 'checkbox')[0];
assert.ok(download.disabled, 'Download is disabled until the license is accepted');
assert.match(text(root), /I have read and accept the license and use restrictions/);
await download.onclick(); assert.equal(calls.length, 0, 'no request without acceptance');
check.checked = true; check.onchange(); assert.equal(download.disabled, false);
await download.onclick();
assert.deepEqual(calls.at(-1), { path: '/api/admin/models/tts/download', body: { package: 'supertonic-3-int8', acceptLicense: true }, method: 'POST', options: { rethrow: true } });
root = draw(library()); assert.equal(button(root, 'Download').disabled, false, 'acceptance survives a re-render');
check.checked = false; check.onchange();
assert.ok(button(draw(library()), 'Download').disabled);
fail = 'Network down'; check.checked = true; check.onchange(); root = draw(library()); await button(root, 'Download').onclick();
assert.match(text(root), /Network down/, 'a failed request is shown on the card'); fail = null;
assert.ok(button(draw(library(), { working: true }), 'Download').disabled);
const other = draw(library({ download: { ...idle, state: 'DOWNLOADING', package: 'other', file: 'a.onnx', received: 1, total: 2 } }));
assert.ok(button(other, 'Download').disabled); assert.match(text(other), /Another voice download is in progress/);

// Progress states.
const file = 'vocoder.int8.onnx';
root = draw(library({ download: { ...idle, state: 'DOWNLOADING', package: 'supertonic-3-int8', file, received: 36325000, total: 145300000 } }));
const bar = all(root, node => node.tagName === 'progress')[0];
assert.equal(bar.max, 145300000); assert.equal(bar.value, 36325000); assert.equal(bar.attributes['aria-valuetext'], '25% downloaded');
assert.match(text(root), /25% · 34\.6 MiB of 138\.6 MiB/); assert.match(text(root), /vocoder\.int8\.onnx/); assert.match(text(root), /Downloading voice model/);
assert.ok(button(root, 'Pause') && !button(root, 'Resume') && button(root, 'Cancel')); assert.equal(button(root, 'Download'), undefined);
await button(root, 'Pause').onclick(); assert.equal(calls.at(-1).path, '/api/admin/models/tts/download/pause'); assert.deepEqual(calls.at(-1).body, {});
await button(root, 'Cancel').onclick(); assert.equal(calls.at(-1).path, '/api/admin/models/tts/download/cancel');
root = draw(library({ download: { ...idle, state: 'PAUSED', package: 'supertonic-3-int8', file, received: 5, total: 10 } }));
assert.match(text(root), /Download paused/); assert.match(text(root), /partial files are kept/); assert.ok(button(root, 'Resume') && !button(root, 'Pause'));
await button(root, 'Resume').onclick(); assert.equal(calls.at(-1).path, '/api/admin/models/tts/download/resume');
root = draw(library({ download: { ...idle, state: 'VERIFYING', package: 'supertonic-3-int8', file, received: 10, total: 10 } }));
assert.ok(!Object.hasOwn(all(root, node => node.tagName === 'progress')[0], 'value')); assert.match(text(root), /Verifying files/); assert.match(text(root), /100%/);
root = draw(library({ download: { ...idle, state: 'FAILED', package: 'supertonic-3-int8', file, received: 3, total: 10, error: 'Checksum mismatch' } }));
assert.match(text(root), /Download failed/); assert.match(text(root), /Checksum mismatch/); assert.ok(button(root, 'Resume') && button(root, 'Cancel'));
assert.equal(all(root, node => node.attributes?.role === 'alert' && node.textContent === 'Checksum mismatch').length, 1);
root = draw(library({ download: { ...idle, state: 'DOWNLOADING', package: 'supertonic-3-int8', file, received: 5, total: 0 } }));
assert.match(text(root), /5\.0 MiB downloaded|downloaded/); assert.equal(all(root, node => node.tagName === 'progress')[0].attributes['aria-valuetext'], 'Download size unavailable');

// Installed: use, voice, speed, stop, remove.
const installed = { id: 'uuid-1', bytes: 145300000, createdAt: 1 };
const withInstalled = (active, status) => library({ packages: [pkg({ installed, active: !!active })], active, status: status ?? { available: !!active, code: active ? null : 'NO_MODEL', reason: null, model: active ? 'Supertonic 3 (int8)' : null } });
root = draw(withInstalled(null));
assert.match(text(root), /Installed/); assert.equal(button(root, 'Download'), undefined); assert.ok(button(root, 'Use for voice')); assert.ok(!button(root, 'Stop using for voice'));
assert.equal(all(root, node => node.textContent === 'In use for voice').length, 0);
await button(root, 'Use for voice').onclick();
assert.deepEqual(calls.at(-1), { path: '/api/admin/models/tts', body: { id: 'uuid-1', voice: 0, speed: 1, quality: 'standard' }, method: 'PUT', options: { rethrow: true } });
root = draw(library({ packages: [pkg({ installed, defaultVoice: 1 })] })); await button(root, 'Use for voice').onclick();
assert.equal(calls.at(-1).body.voice, 1, 'a new selection starts with the package default voice');
root = draw(withInstalled(null)); await button(root, 'Use for voice').onclick();
const [voiceSelect, qualitySelect] = all(root, node => node.tagName === 'select'), [speed] = all(root, node => node.type === 'range');
assert.equal(speed.min, '0.8'); assert.equal(speed.max, '1.3'); assert.equal(speed.step, '0.05'); assert.ok(voiceSelect.attributes['aria-label']);
assert.deepEqual(all(qualitySelect, node => node.tagName === 'option').map(node => node.value), ['fast', 'standard', 'high']); assert.equal(qualitySelect.value, 'standard');
const before = calls.length; voiceSelect.value = '1'; voiceSelect.onchange(); assert.equal(calls.length, before, 'an unused package only remembers its voice');
root = draw(withInstalled(null)); await button(root, 'Use for voice').onclick(); assert.equal(calls.at(-1).body.voice, 1, 'remembered voice is used');

root = draw(withInstalled({ id: 'uuid-1', voice: 1, speed: 1.15 }));
assert.ok(button(root, 'Stop using for voice') && !button(root, 'Use for voice')); assert.equal(all(root, node => node.textContent === 'In use for voice').length, 1);
assert.match(text(root), /Voice output is ready with Supertonic 3/); assert.equal(root.children[3].dataset.ttsActive, 'true');
const [liveVoice] = all(root, node => node.tagName === 'select'), [liveSpeed] = all(root, node => node.type === 'range');
assert.equal(liveVoice.value, '1'); assert.equal(liveSpeed.value, '1.15'); assert.match(text(root), /1\.15×/);
liveVoice.value = '0'; await liveVoice.onchange();
assert.deepEqual(calls.at(-1), { path: '/api/admin/models/tts', body: { id: 'uuid-1', voice: 0, speed: 1.15, quality: 'standard' }, method: 'PUT', options: { rethrow: true } });
liveSpeed.value = '0.95'; liveSpeed.oninput(); assert.match(text(root), /0\.95×/); const count = calls.length; liveSpeed.onchange();
assert.equal(calls.length, count + 1); assert.deepEqual(calls.at(-1).body, { id: 'uuid-1', voice: 0, speed: 0.95, quality: 'standard' });
const [, liveQuality] = all(root, node => node.tagName === 'select'); assert.equal(liveQuality.value, 'standard'); liveQuality.value = 'high'; liveQuality.onchange(); assert.equal(calls.at(-1).body.quality, 'high', 'quality change on the active voice is sent at once');
await button(root, 'Stop using for voice').onclick(); assert.equal(calls.at(-1).body.id, null); assert.equal(calls.at(-1).method, 'PUT');

// Remove asks first and then deletes.
confirmAnswer = false; root = draw(withInstalled(null)); const mark = calls.length;
await button(root, 'Remove').onclick(); assert.equal(confirmations.length, 1); assert.equal(calls.length, mark, 'declined: nothing is sent');
confirmAnswer = true; await button(root, 'Remove').onclick();
assert.deepEqual(calls.at(-1), { path: '/api/admin/models/tts/uuid-1', body: {}, method: 'DELETE', options: { rethrow: true } });
assert.ok(button(draw(withInstalled(null), { working: true }), 'Remove').disabled);

// Engine status.
root = draw(library()); assert.match(text(root), /No voice model is in use/);
root = draw(withInstalled({ id: 'uuid-1', voice: 0, speed: 1 }, { available: false, code: 'ENGINE_UNAVAILABLE', reason: 'Native library missing', model: null }));
assert.match(text(root), /The voice engine is unavailable: Native library missing/);
assert.equal(all(root, node => node.attributes?.role === 'alert' && /engine is unavailable/.test(node.textContent)).length, 1);
root = draw(withInstalled(null, { available: false, code: 'STARTING', reason: null, model: null })); assert.match(text(root), /starting/);
assert.match(text(draw({ packages: [], download: idle, status: null })), /No voice packages are available/);

// Memory line: estimate from the package size, labelled measured only when a measurement exists, with the idle unload in minutes.
assert.equal(tts.memoryLine(null, 300), null); assert.equal(tts.memoryLine({ bytes: 0, basis: 'estimate' }, 300), null);
assert.equal(tts.memoryLine({ bytes: 312475648, basis: 'estimate' }, 300), 'Uses about 298 MiB while speaking (estimate); unloaded after 5 min idle');
assert.equal(tts.memoryLine({ bytes: 1 << 28, basis: 'measured' }, 300), 'Uses about 256 MiB while speaking (measured); unloaded after 5 min idle');
assert.equal(tts.memoryLine({ bytes: 1 << 28, basis: 'estimate' }, undefined), 'Uses about 256 MiB while speaking (estimate)');
assert.equal(tts.memoryLine({ bytes: 1610612736, basis: 'estimate' }, undefined), 'Uses about 1.50 GiB while speaking (estimate)');
root = draw(library({ packages: [pkg({ memory: { bytes: 312475648, basis: 'estimate' } })], idleUnloadSeconds: 300 }));
assert.match(text(root), /Uses about 298 MiB while speaking \(estimate\); unloaded after 5 min idle/);
assert.equal(all(root, node => node.dataset?.ttsMemory === 'estimate').length, 1);
root = draw(library()); assert.doesNotMatch(text(root), /Uses about/, 'no figure, no line');

// Server strings are text, never markup.
const hostile = draw(library({ packages: [pkg({ name: '<img src=x onerror=alert(1)>' })] }));
assert.match(text(hostile), /<img src=x/); assert.equal(all(hostile, node => node.tagName === 'img').length, 0);
console.log('tts model web checks passed');

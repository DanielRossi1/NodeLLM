// Web review fixes (19 December): deadlines, TTS in-place progress, Escape/Tab rules of the drawer, stale-reply guards, and the other small contracts.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
globalThis.window = { addEventListener() {}, removeEventListener() {}, dispatchEvent() {} };
globalThis.document = { querySelector: () => null };
const read = path => readFileSync(new URL(`../web/${path}`, import.meta.url), 'utf8');

// 4. Hub search and variant listing wait for Hugging Face; the GPU self-test answers 202 at once and keeps the default.
const { deadlineFor } = await import('../web/api.js');
assert.ok(deadlineFor('/api/admin/models/search') >= 30000, 'search outlasts the node Hub read timeout');
assert.ok(deadlineFor('/api/admin/models/variants') >= 40000, 'variants may read several headers');
assert.equal(deadlineFor('/api/admin/models/estimate'), 45000);
assert.equal(deadlineFor('/api/history/export'), 120000);
assert.equal(deadlineFor('/api/admin/inference-device/selftest'), 10000, 'selftest returns 202 immediately');
assert.equal(deadlineFor('/api/chats'), 10000);

// 6. The voice section: a progress tick keeps the structure stamp, patches the bar in place; real changes rebuild.
const tts = await import('../web/model-tts.js');
const base = { packages: [{ id: 'a' }], active: null, download: { state: 'DOWNLOADING', package: 'a', file: 'f', received: 1, total: 100 } };
const tick = { ...base, download: { ...base.download, received: 50 } };
assert.equal(tts.structureStamp(base), tts.structureStamp(tick), 'received bytes do not change the structure');
assert.notEqual(tts.structureStamp(base), tts.structureStamp({ ...base, download: { ...base.download, state: 'PAUSED' } }), 'a state change rebuilds');
const bar = { attrs: {}, setAttribute(k, v) { this.attrs[k] = v; } }, line = { textContent: '' };
tts.updateProgress({ querySelector: selector => selector.endsWith('progress') ? bar : line }, tick.download);
assert.equal(bar.value, 50); assert.equal(bar.max, 100); assert.match(line.textContent, /^50%/); assert.equal(bar.attrs['aria-valuetext'], '50% downloaded');
const page = read('models-page.js');
assert.match(page, /voices\.contains\(document\.activeElement\)\) return/, 'no rebuild while a voice control has focus');
assert.doesNotMatch(page, /data\.speech,data\.tts/, 'the library stamp no longer carries TTS progress');

// 7. The Download button stays disabled while a download record is active.
const variants = read('model-variants.js');
assert.match(variants, /download\.disabled=!eligible\|\|held\|\|busy\(\)/, 'busy() keeps the button disabled');
assert.doesNotMatch(variants, /finally\{[^}]*download\.disabled=false/, 'the click no longer re-enables the button');
assert.match(page, /downloadActive[\s\S]*variantCards\.forEach\(card => card\.sync\(\)\)/, 'every poll re-syncs the cards');

// 1-2. History drawer: Escape yields to dialogs and never closes a pinned drawer; the Tab trap and aria-modal apply to the overlay only.
const drawer = read('history-drawer.js');
assert.match(drawer, /event\.defaultPrevented \|\| event\.target\?\.closest\?\.\('dialog\[open\], #file-viewer'\)/, 'Escape ignores handled events and dialogs');
assert.match(drawer, /if \(!pinned\(\)\) \{ event\.preventDefault\(\); close\(\); \}/, 'a pinned drawer is not closed by Escape');
assert.match(drawer, /open && !pinned\(\) && event\.key === 'Tab'/, 'no Tab trap while pinned');
assert.match(drawer, /setAttribute\('aria-modal', String\(!pinned\(\)\)\)/, 'aria-modal only for the overlay');

// 3. node settings: a reply overtaken by a newer refresh is discarded.
const nodeState = read('node-settings-state.js');
assert.match(nodeState, /const captured = \+\+revision;/); assert.match(nodeState, /captured !== revision\) return;/);

// 5. The Copied label is restored for a new key and on dismiss.
const admin = read('admin-state.js');
assert.match(admin, /secret-dismiss'\)\.onclick = \(\) => \{[^}]*resetCopy\(\)/); assert.match(admin, /if \(result\.secret\) \{ resetCopy\(\)/);

// 8. The per-tool switch records the change only after the node accepted it, and reverts when busy or failed.
const mcp = read('mcp-ui.js');
assert.match(mcp, /if \(busy\) \{ choice\.checked = !checked;/); assert.doesNotMatch(mcp, /else disabled\.add\(tool\.name\);\s*run/);
assert.match(mcp, /await client\(path, \{ method: 'PUT', body: JSON\.stringify\(\{ disabledTools: \[\.\.\.next\] \}\) \}\); disabled\.clear\(\)/);

// 10. The file viewer inerts the page behind it (behaviour: file_viewer_checks.mjs).
assert.match(read('file-viewer.js'), /releaseBackground = isolateBackground\(root\)/);

// 11. Queue Cancel: disabled during the call, a 404 means it is already gone.
const status = read('status-page.js');
assert.match(status, /if \(cancel\.disabled\) return; cancel\.disabled = true;/); assert.match(status, /failure\.status === 404\) refresh\(\)/);

// 12. The avatar initial takes a whole code point, not half of an emoji.
const initial = name => ([...name][0] || '').toUpperCase();
assert.equal(initial('😀 Ada'), '😀'); assert.equal(initial('ada'), 'A');
assert.match(read('personal-settings.js'), /\(\[\.\.\.profile\.displayName\]\[0\] \|\| ''\)\.toUpperCase\(\)/);

// 13. Skill names are encoded in every path.
const library = read('skills-library.js');
assert.equal(/\/api\/skills\/(own\/)?\$\{(skill\.name|editing)/.test(library), false, 'no raw skill name in a path');
assert.equal((library.match(/encodeURIComponent/g) || []).length, 4);

// 14. The + menu takes focus when it opens and gives it back when it closes from inside.
const controls = read('tool-controls.js');
assert.match(controls, /tabindex="-1"/); assert.match(controls, /if \(!menu\.hidden\) menu\.focus\?\.\(\)/); assert.match(controls, /if \(inside\) toggle\.focus\?\.\(\)/);

// 15. The address list is reloaded on nodellm:updated.
const connect = read('connect-device.js');
assert.match(connect, /addEventListener\('nodellm:updated', refreshOnUpdate\)/); assert.match(connect, /if \(urls\.includes\(kept\)\) select\.value = kept/);
console.log('Web review checks passed');

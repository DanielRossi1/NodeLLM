// CSP of the live HTML preview frame: the meta in web/sandbox-frame.html and the header the gateway sends must carry the
// same fetch policy as the saved file (web/html-preview-policy.js). Presence and values are asserted, not only the words.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { PREVIEW_CSP } from '../web/html-preview-policy.js';

const frame = fs.readFileSync(new URL('../web/sandbox-frame.html', import.meta.url), 'utf8');
const sandboxKotlin = fs.readFileSync(new URL('../gateway/src/main/kotlin/nodellm/gateway/SandboxAssets.kt', import.meta.url), 'utf8');

// 1. The frame document carries exactly one CSP meta, with the shared policy, before any script runs.
const metas = [...frame.matchAll(/<meta\s+http-equiv="Content-Security-Policy"\s+content="([^"]*)"\s*>/gi)];
assert.equal(metas.length, 1, 'sandbox frame has exactly one Content-Security-Policy meta');
assert.equal(metas[0][1], PREVIEW_CSP, 'frame meta carries the shared preview policy');
assert.ok(metas[0].index < frame.indexOf('<script>'), 'the CSP meta precedes the frame script');

// 2. The gateway header for the same frame: its literal pieces, joined, start with the shared policy and add only the
//    header-only directives (frame-ancestors, sandbox), which a meta cannot carry.
const headerMatch = sandboxKotlin.match(/"Content-Security-Policy" to ((?:\s*"[^"]*"\s*\+?)+)/);
assert.ok(headerMatch, 'SandboxAssets.kt declares the frame Content-Security-Policy header');
const header = [...headerMatch[1].matchAll(/"([^"]*)"/g)].map(piece => piece[1]).join('');
assert.ok(header.startsWith(PREVIEW_CSP), `header starts with the shared policy: ${header}`);
assert.equal(header.slice(PREVIEW_CSP.length), '; frame-ancestors \'self\'; sandbox allow-scripts', 'header adds only frame-ancestors and sandbox');

// 3. Values: no network, no blob, no eval, no wildcard; the directives the preview needs are present with the intended sources.
const directives = Object.fromEntries(PREVIEW_CSP.split(';').map(part => part.trim()).filter(Boolean)
  .map(part => { const [name, ...sources] = part.split(/\s+/); return [name, sources]; }));
assert.deepEqual(directives['default-src'], ["'none'"], 'default-src is none');
assert.deepEqual(directives['connect-src'], ["'none'"], 'connect-src is none: no fetch, XHR or WebSocket');
assert.deepEqual(directives['form-action'], ["'none'"], 'form-action is none');
assert.deepEqual(directives['frame-src'], ["'none'"], 'frame-src is none');
assert.deepEqual(directives['worker-src'], ["'none'"], 'worker-src is none');
assert.deepEqual(directives['object-src'], ["'none'"], 'object-src is none');
assert.deepEqual(directives['base-uri'], ["'none'"], 'base-uri is none');
assert.deepEqual(directives['script-src'], ["'unsafe-inline'"], 'script-src allows only the frame\'s inline scripts');
assert.deepEqual(directives['style-src'], ["'unsafe-inline'"], 'style-src allows inline styles only');
assert.deepEqual(directives['img-src'], ['data:'], 'img-src allows data: images only');
assert.deepEqual(directives['font-src'], ['data:'], 'font-src allows data: fonts only');
const tokens = PREVIEW_CSP.split(/[\s;]+/);
for (const forbidden of ['http:', 'https:', 'ws:', 'wss:', 'blob:', 'filesystem:', '*', "'unsafe-eval'"])
  assert.ok(!tokens.includes(forbidden), `policy has no ${forbidden}`);
assert.ok(!header.includes('allow-same-origin'), 'the frame sandbox never grants same-origin');
console.log('Sandbox frame CSP checks passed: one meta before the script, header carries the shared policy, network and eval sources absent');

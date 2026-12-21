import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { notices, markup } from '../web/license-notices.js';
import { markup as preferences } from '../web/personal-settings.js';

const root = new URL('../', import.meta.url);
const read = name => readFileSync(new URL(name, root));
const digest = data => createHash('sha256').update(data).digest('hex');
// Exact upstream texts pinned by component revision in docs/dependencies.md.
const apache = 'cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30';
const pinned = {
  'gson.txt': apache, 'kotlin.txt': apache,
  'bouncycastle.txt': '0e01f1549c9022f406392ac2947d32223b7c2e977d21ea2f8c182fdeb4dae5fd',
  'pdfbox.txt': '8ceed6051cbd7f6d5d56bad8ca5e73f0414fb13cbe0c4170f7c4c9beaa1a7679',
  'pdfbox-NOTICE.txt': '8191c60848b9e5666a1ee50a65a7f6eab7339dc1ea20b52092f3eac5ef10d0cd',
  'kotlin-copyright.txt': 'e2047ed7177b71a0e09d4bfbd8f812a2d1567a36d8c5778d8d31ddda9a440dda',
  'kotlin-boost.txt': '8d8291caf1cee26d23acf3eb67c9f9a2d58f1c681b16a4fbe8cbfb9e3c0b5a9b',
};
for (const [name, expected] of Object.entries(pinned)) {
  const data = read('web/licenses/' + name);
  assert.equal(digest(data), expected, name);
  assert.notEqual(digest(data.subarray(1)), expected, 'Truncated legal text must fail the pin');
}
const hrefs = notices.flatMap(([, links]) => links.map(([, href]) => href));
assert.equal(new Set(hrefs).size, hrefs.length, 'No repeated legal-text links');
for (const file of readdirSync(new URL('web/licenses/', root)).filter(name => name.endsWith('.txt')))
  assert.ok(hrefs.includes('/licenses/' + file), 'Unlisted packaged legal text: ' + file);
assert.ok(hrefs.includes('/fonts/bricolage-OFL.txt'));
// The Silero model is packaged in the APK (assets/stt), so the notice must not say otherwise.
const notice = read('THIRD_PARTY_NOTICES.md').toString();
assert.doesNotMatch(notice, /not bundled in the APK/, 'THIRD_PARTY_NOTICES: Silero VAD is an APK asset');
assert.match(notice, /assets\/stt\/ggml-silero-v6\.2\.0\.bin/, 'THIRD_PARTY_NOTICES names the packaged Silero asset');
for (const file of ['whisper.cpp.txt', 'silero-vad.txt']) assert.ok(notice.includes('web/licenses/' + file), 'THIRD_PARTY_NOTICES links ' + file);
const routeText = read('gateway/src/main/kotlin/nodellm/gateway/WebAssets.kt').toString() +
  read('gateway/src/main/kotlin/nodellm/gateway/MathAssets.kt').toString();
for (const href of hrefs) {
  assert.ok(read('web' + href).length > 0, href);
  assert.ok(routeText.includes('"' + href.replace(/^\//, '') + '"'), 'Missing explicit route: ' + href);
}
const html = markup();
assert.match(html, /<details[^>]*><summary>Licenses and notices<\/summary>/);
assert.equal((html.match(/rel="noopener"/g) || []).length, hrefs.length);
assert.equal((html.match(/aria-label=/g) || []).length, hrefs.length);
assert.ok(preferences().includes(html), 'Profile must expose legal-text index without a session');
assert.doesNotMatch(html, /https?:|onclick=|<script|style=|compiler distribution/i);
console.log('License checks passed: seven pinned texts, all packaged text links routed, accessible Profile index');

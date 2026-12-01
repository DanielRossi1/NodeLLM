// Run gating from the node's language list: one request per session, fallback when it fails, extension-based gating.
import assert from 'node:assert/strict';
import { sandboxLanguages, runLanguageFor, forgetSandboxLanguages, FALLBACK_LANGUAGES } from '../web/sandbox-languages.js';

const ids = list => list.map(language => language.id);
const serverList = { languages: [
  { id: 'javascript', label: 'JavaScript', runtime: 'QuickJS 2026-06-04', extensions: ['js'] },
  { id: 'python', label: 'Python', runtime: 'MicroPython 1.29.0', extensions: ['py'] },
  { id: 'lua', label: 'Lua', runtime: 'Lua 5.4.9', extensions: ['lua'] },
  { id: 'sql', label: 'SQL', runtime: 'SQLite 3.54.1', extensions: ['SQL'] },
] };
let calls = 0;
const answering = async path => { calls++; assert.equal(path, '/api/sandbox/languages'); return serverList; };

// One request per session, even for concurrent callers; the server's extensions are normalised to lower case.
const [first, second] = await Promise.all([sandboxLanguages(answering), sandboxLanguages(answering)]);
assert.equal(calls, 1, 'concurrent callers share one request');
assert.deepEqual(ids(first), ['javascript', 'python', 'lua', 'sql']);
assert.deepEqual(first.find(language => language.id === 'sql').extensions, ['sql']);
assert.equal(await sandboxLanguages(answering), second);
assert.equal(calls, 1, 'a successful list is cached for the session');

// Gating follows the server list by extension: a new language needs no web change.
assert.equal(runLanguageFor('work/main.lua', first).id, 'lua', '.lua runs as Lua');
assert.equal(runLanguageFor('db/init.sql', first).id, 'sql', '.sql runs as SQL');
assert.equal(runLanguageFor('db/INIT.SQL', first).id, 'sql', 'extensions match case-insensitively');
assert.equal(runLanguageFor('notes.md', first), null, 'Markdown is never run');
assert.equal(runLanguageFor('README', first), null, 'a file without an extension is never run');
assert.equal(runLanguageFor('dir.py/readme', first), null, 'a dot in a folder name is not an extension');
assert.equal(runLanguageFor('a.py', []), null, 'an empty server list gates everything');
assert.equal(runLanguageFor('src/app.js', first).label, 'JavaScript');

// A dead or malformed node gives the built-in pair, and that answer is not cached: the next open asks again.
forgetSandboxLanguages();
const offline = async () => { throw new Error('offline'); };
const fallback = await sandboxLanguages(offline);
assert.deepEqual(ids(fallback), ['javascript', 'python'], 'fallback is JavaScript and Python');
assert.equal(runLanguageFor('work/main.lua', fallback), null, 'fallback does not offer Lua');
assert.equal(runLanguageFor('work/main.py', fallback).id, 'python');
assert.deepEqual(ids(FALLBACK_LANGUAGES), ['javascript', 'python']);
const later = await sandboxLanguages(answering);
assert.equal(ids(later).includes('lua'), true, 'after a failure the node is asked again');

forgetSandboxLanguages();
const malformed = [{ languages: 'nope' }, { languages: [{ id: 'lua' }] }, { languages: [{ id: 'lua', label: 'Lua', extensions: [3] }] }, {}];
for (const body of malformed) assert.deepEqual(ids(await sandboxLanguages(async () => body)), ['javascript', 'python'], JSON.stringify(body));
// One unreadable entry fails the whole answer, so a partial list never hides a language silently.
forgetSandboxLanguages();
assert.deepEqual(ids(await sandboxLanguages(async () => ({ languages: [serverList.languages[2], { id: 'x' }] }))), ['javascript', 'python']);
// A request still waiting on one client must not block a caller that holds another client.
forgetSandboxLanguages();
let release;const stalled=new Promise(done=>{release=done;});
const waiting=sandboxLanguages(async()=>stalled);
const direct=await sandboxLanguages(answering);
assert.equal(ids(direct).includes('lua'), true, 'a second client is answered without waiting');
release(serverList);await waiting;
forgetSandboxLanguages();
console.log('Sandbox language checks passed: one request per session, extension gating, fallback and malformed answers not cached');

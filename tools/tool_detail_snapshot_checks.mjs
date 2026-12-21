// Builds saved tool-card records with the browser's own functions (web/tool-history.js -> web/tool-display.js)
// and compares them with the shared fixture that the Kotlin check validates. Run with --write to regenerate it.
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {append} from '../web/tool-history.js';
import {DETAIL_BYTES, snapshot} from '../web/tool-display.js';
import {transportBytes} from '../web/message-budget.js';

const fixturePath = 'gateway/src/test/resources/tool-detail-snapshots.json';
const RUN = '6f1c2e2a-0d8b-4c57-9a52-2f0a7c1d9e10';
const toolRun = n => `0b1f7a3e-5c2d-4e8f-9a61-3d2c4b5a${String(n).padStart(4, '0')}`;
const PROJECT = '3c9d2f10-7a4b-4e21-8f6d-9b0a1c2d3e4f';
const long = (unit, count) => unit.repeat(count);

// One completed tool call, recorded the same way the chat records a run event stream.
function record(n, name, args, result, state = 'COMPLETED', bound) {
  const id = toolRun(n);
  const start = {runId: id, call: {name, arguments: args}, ...(bound ? {bound} : {})};
  const events = [{type: 'tool_start', createdAt: 1700000000100, data: start}];
  if (result) events.push({type: 'tool_end', createdAt: 1700000000900, data: {runId: id, result}});
  const messages = [];
  append(messages, {id: RUN, state: 'COMPLETED', events});
  assert.equal(messages.length, 1, `one tool record for ${name}`);
  return JSON.parse(JSON.stringify(messages[0]));
}

const write = {project: PROJECT, path: 'notes/fib.py', content: 'a = 0\n'};
const cases = {
  'project.write_file completed with change': record(0, 'project.write_file', write,
    {output: 'Wrote notes/fib.py (version 3)', metadata: {path: 'notes/fib.py', version: 3, beforeSha: 'a'.repeat(64), afterSha: 'b'.repeat(64), diff: '@@ -1 +1 @@\n-a\n+b'}}),
  'project.edit_file completed without version': record(1, 'project.edit_file',
    {project: PROJECT, path: 'notes/fib.py', old_text: 'a = 0', new_text: 'a = 1'},
    {output: 'Edited', metadata: {path: 'notes/fib.py', beforeSha: null, afterSha: 'c'.repeat(64)}}),
  'project.delete_file completed': record(2, 'project.delete_file', {project: PROJECT, path: 'old.txt'},
    {output: 'Deleted old.txt', metadata: {path: 'old.txt', version: 5, beforeSha: 'd'.repeat(64), afterSha: null}}),
  'project.move_file completed with replaced target': record(3, 'project.move_file',
    {project: PROJECT, path: 'a.md', to: 'b.md', overwrite: 'true'},
    {output: 'Moved a.md to b.md', metadata: {path: 'b.md', from: 'a.md', replaced: true, version: 2, beforeSha: 'e'.repeat(64), afterSha: 'e'.repeat(64), diff: ''}}),
  'project.move_file completed to a new path': record(4, 'project.move_file',
    {project: PROJECT, path: 'a.md', to: 'b.md'},
    {output: 'Moved a.md to b.md', metadata: {path: 'b.md', from: 'a.md', replaced: false, version: 1, beforeSha: 'f'.repeat(64), afterSha: 'f'.repeat(64), diff: ''}}),
  'project.move_file with a long accented path': record(5, 'project.move_file',
    {project: PROJECT, path: 'x.md', to: 'y.md'},
    {output: 'Moved', metadata: {path: `cartella-è/${long('à', 200)}.md`, from: `cartella-è/${long('ò', 200)}.md`, replaced: false, version: 1, beforeSha: null, afterSha: 'g'.repeat(64), diff: ''}}),
  'project.write_file with a diff over the card budget': record(6, 'project.write_file', write,
    {output: 'Wrote', metadata: {path: 'big.txt', version: 9, beforeSha: 'h'.repeat(64), afterSha: 'i'.repeat(64), diff: long('+riga di prova\n', 4000)}}),
  'code.run failed with exception and streams': record(7, 'code.run', {language: 'python', code: 'print(x)'},
    {output: 'NameError', failed: true, metadata: {language: 'python', source: 'inline', exception: 'NameError: name x is not defined', exitStatus: 1, timedOut: false, stdout: '', stderr: 'Traceback'}}, 'FAILED'),
  'code.run timed out with a large stream': record(8, 'code.run', {path: 'main.js'},
    {output: 'timeout', failed: true, metadata: {language: 'javascript', source: 'main.js', exitStatus: 137, timedOut: true, stdout: long('linea\n', 9000), stderr: ''}}, 'FAILED'),
  'mcp.tools with no arguments': record(9, 'mcp.tools', {}, {output: '[]', metadata: {}}),
  // Server-bound project arguments arrive in the run event as `bound` and are saved with the card (Undo needs the project).
  'project.move_file completed with bound project': record(11, 'project.move_file',
    {project: PROJECT, path: 'a.md', to: 'c.md'},
    {output: 'Moved a.md to c.md', metadata: {path: 'c.md', from: 'a.md', replaced: false, version: 1, beforeSha: 'j'.repeat(64), afterSha: 'j'.repeat(64), diff: ''}},
    'COMPLETED', {project: PROJECT}),
  'mcp.tools with an empty bound map': record(12, 'mcp.tools', {}, {output: '[]', metadata: {}}, 'COMPLETED', {}),
  // Browser card: a JPEG preview made for the user (metadata only, never model output); anything else is not kept.
  'browser.open with a page preview': record(13, 'browser.open', {url: 'https://example.com/'},
    {output: 'Browser page', sources: [{title: 'Example', url: 'https://example.com/'}], metadata: {contentTrusted: false, thumbnail: 'data:image/jpeg;base64,/9j/4AAQSkZJRg=='}}),
  'browser.read ignores a preview that is not a JPEG data URL': record(14, 'browser.read', {},
    {output: 'Browser page', metadata: {thumbnail: 'https://tracker.example/pixel.gif'}}),
  // A tool that returned pictures: the node stored them for the user; the card keeps only their attachment IDs.
  'camera.snap with two stored pictures': record(15, 'camera.snap', {note: 'front'},
    {output: 'Picture taken.', metadata: {contentTrusted: false, imageIds: ['7a1d4c52-3b9e-4f60-8c21-5d0e9a6b1f33', '2e8b6f10-9c4a-4d57-a3b2-1f7c0d5e8a94']}}),
  'camera.snap ignores picture IDs that are not attachment IDs': record(16, 'camera.snap', {note: 'front'},
    {output: 'Picture taken.', metadata: {imageIds: ['../../etc/passwd']}}),
  'tool still waiting for approval': record(10, 'project.write_file', write, null, 'WAITING_APPROVAL'),
};

const generated = Object.entries(cases).map(([label, value]) => ({label, record: value}));
for (const {label, record: value} of generated) {
  const details = value.toolDetails;
  assert.ok(transportBytes(details) <= DETAIL_BYTES, `${label}: card within ${DETAIL_BYTES} bytes`);
}
// The budget paths must really run: the large diff and the large stream were shortened and flagged.
assert.equal(cases['project.write_file with a diff over the card budget'].toolDetails.change.diffTruncated, true);
assert.equal(cases['code.run timed out with a large stream'].toolDetails.truncated, true);
assert.equal(cases['project.move_file with a long accented path'].toolDetails.change.from.length, 160, 'web slices paths to 160 units');
assert.match(cases['browser.open with a page preview'].toolDetails.thumbnail, /^data:image\/jpeg;base64,/);
assert.deepEqual(cases['camera.snap with two stored pictures'].toolDetails.imageIds, ['7a1d4c52-3b9e-4f60-8c21-5d0e9a6b1f33', '2e8b6f10-9c4a-4d57-a3b2-1f7c0d5e8a94']);
assert.equal(cases['camera.snap ignores picture IDs that are not attachment IDs'].toolDetails.imageIds, undefined);
assert.equal(cases['browser.read ignores a preview that is not a JPEG data URL'].toolDetails.thumbnail, undefined);
// A call without a result still produces a bounded card (the waiting state above has none).
assert.equal(snapshot({name: 'code.run', arguments: {}}, undefined).name, 'code.run');

// Cross-check against the node schema: every saved card key must be one WorkspaceToolDetails.kt names (required or optional),
// so a browser field the node does not know fails here instead of blocking a conversation at send time.
const schemaSource = readFileSync(fileURLToPath(new URL('../gateway/src/main/kotlin/nodellm/gateway/WorkspaceToolDetails.kt', import.meta.url)), 'utf8');
const schemaKeys = name => new Set([...schemaSource.matchAll(new RegExp(`private val ${name} = setOf\\(([\\s\\S]*?)\\)`, 'g'))]
  .flatMap(match => [...match[1].matchAll(/"([^"]+)"/g)].map(item => item[1])));
const known = new Set([...schemaKeys('required'), ...schemaKeys('optional')]);
assert.ok(known.has('bound') && known.has('endedAt'), 'schema keys are read from WorkspaceToolDetails.kt');
for (const {label, record: value} of generated) {
  for (const key of Object.keys(value.toolDetails)) assert.ok(known.has(key), `${label}: toolDetails.${key} is not a node field`);
  if (value.toolDetails.bound) assert.ok(Object.values(value.toolDetails.bound).every(item => typeof item === 'string' && item.length <= 256), `${label}: bound values are short text`);
}
assert.deepEqual(cases['project.move_file completed with bound project'].toolDetails.bound, {project: PROJECT});

const json = JSON.stringify(generated, null, 2) + '\n';
if (process.argv.includes('--write')) writeFileSync(fixturePath, json);
else assert.equal(readFileSync(fixturePath, 'utf8'), json, `fixture is stale; run: node tools/tool_detail_snapshot_checks.mjs --write`);
console.log(`Tool detail snapshot checks passed: ${generated.length} browser-built records match ${fixturePath}`);

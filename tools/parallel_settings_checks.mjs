// Administration "Parallel requests" (docs/continuous-batching.md): the form, its bounds and the route it saves to.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {markup} from '../web/node-settings.js';
const html = markup();
assert.match(html, /<form id="parallel-form">/, 'form present in the Priority panel');
assert.match(html, /<input id="node-parallel" type="number" min="1" max="4" required>/, 'bounded like the route (1..4)');
assert.equal((html.match(/id="node-parallel"/g) || []).length, 1, 'one input');
const state = readFileSync(new URL('../web/node-settings-state.js', import.meta.url), 'utf8');
assert.match(state, /submit\('parallel-form', '\/api\/admin\/parallel', \(\) => \(\{ parallelRequests: Number\(field\('node-parallel'\)\.value\) \}\)/, 'saves to the master route');
assert.match(state, /\['parallel-form', \['node-parallel'\]\]/, 'unsaved edits survive the 5 s refresh');
console.log('Parallel settings checks passed: bounded form in Priority, master route, edits kept across refresh');

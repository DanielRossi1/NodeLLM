// tools/eval/image-ui.js: the load phase accepts a model id, a file name or a display name and fails fast, naming the installed models, on a mismatch.
import vm from 'node:vm';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
const context = {}; vm.createContext(context);
vm.runInContext(await readFile(new URL('./eval/image-ui.js', import.meta.url), 'utf8'), context);
const ui = context.__imageUi, list = [{id: 'a1b2', name: 'Qwen3.5-2B-Q4_K_M.gguf', displayName: 'Qwen3.5 2B'}, {id: 'c3d4', name: 'Qwen3VL-2B-Q4_K_M.gguf'}];
for (const wanted of ['a1b2', 'Qwen3.5-2B-Q4_K_M.gguf', 'Qwen3.5 2B']) assert.deepEqual(ui.match(list, wanted).id, 'a1b2');
assert.ok(ui.match(list, 'c3d4').names.includes('Qwen3VL-2B-Q4_K_M.gguf'), 'caps may report the file name for an id');
assert.throws(() => ui.match(list, 'nope'), error => error.message.includes('No installed model matches "nope"') && error.message.includes('c3d4'));
console.log('Image UI eval checks passed: model id, file name and display name resolve; an unknown model fails at once');

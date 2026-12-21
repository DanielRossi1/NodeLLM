// Context wording in the preset editor and the memory card: mode, ceiling, loaded instance, and what-if reload wording.
import assert from 'node:assert/strict';
import {modeText} from '../web/model-cache.js';
import {render} from '../web/model-memory.js';

assert.equal(modeText({automatic:true,ceiling:32768,loaded:2048}),
  'Mode: Automatic · ceiling 32768 tokens (model and engine maximum) · Loaded now with 2048 tokens.');
assert.equal(modeText({automatic:true,ceiling:32768,loaded:null}),
  'Mode: Automatic · ceiling 32768 tokens (model and engine maximum) · No model loaded.');
assert.equal(modeText({automatic:false,context:4096,output:512,loaded:4096}),
  'Mode: Manual · 4096 tokens · Loaded now with 4096 tokens. Output cap 512; up to 3584 remain for input, instructions and tools.');
assert.equal(modeText({automatic:false,context:4096,output:512,loaded:0}).includes('No model loaded'), true, 'zero is not a loaded context');

// Minimal DOM: records text, classes and rows of the memory card.
class Node {
  constructor(tag){this.tagName=tag;this.children=[];this.className='';this.textContent='';}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(){this.children=[];this.textContent='';}
  setAttribute(){}
  get rows(){return this.children.filter(n=>n.tagName==='table').flatMap(t=>t.children);}
}
globalThis.document={createElement:tag=>new Node(tag)};
const card=(memory)=>{const root=new Node('div');render(root,memory);return root;};
const loaded=card({fit:'LOADED',contextSize:2048,weightsBytes:1,kvBytes:1,estimatedRequiredBytes:2,ramAvailableBytes:3,maximumContextTokens:0,note:'Estimate.'});
assert.equal(loaded.children[0].textContent,'Loaded with this context and KV cache');
assert.equal(loaded.children[0].className,'', 'the loaded instance is not styled as an error');
const ceiling=loaded.rows.at(-1);
assert.equal(ceiling.children[0].textContent,'If reloaded now, free RAM allows');
assert.equal(ceiling.children[1].textContent,'Too little free RAM for a reload now');
assert.match(loaded.children.at(-1).textContent,/running instance is unaffected/);
const fresh=card({fit:'INSUFFICIENT',contextSize:2048,maximumContextTokens:0,weightsBytes:1,ramAvailableBytes:1,note:'Estimate.'});
assert.equal(fresh.children[0].className,'error','a fresh load that does not fit is still flagged');
assert.equal(fresh.rows.at(-1).children[0].textContent,'New-load context ceiling');
assert.equal(fresh.rows.at(-1).children[1].textContent,'Insufficient free RAM');
const ok=card({fit:'REDUCE_CONTEXT',contextSize:4096,maximumContextTokens:2048,note:'Estimate.'});
assert.equal(ok.rows.at(-1).children[1].textContent,'2048 tokens');
console.log('Model budget checks passed: preset mode line, loaded-instance wording, what-if ceiling not styled as an error');

// Regression: Status read ActivityManager.availMem while planners used /proc MemAvailable; both must use ModelStorage.availableRam.
{
  const { readFileSync } = await import('node:fs');
  const source = readFileSync(new URL('../android/app/src/main/java/nodellm/android/NodeDiagnostics.kt', import.meta.url), 'utf8');
  const line = source.split('\n').find(text => text.includes('"ramAvailableBytes"'));
  assert(line?.includes('node.modelStorage.availableRam()'), 'Status ramAvailableBytes uses the planning RAM source');
  assert(!/"ramAvailableBytes" to memory\.availMem/.test(source), 'Status no longer reads availMem directly');
}

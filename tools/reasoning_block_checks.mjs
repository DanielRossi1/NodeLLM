// Reasoning block visibility: no block without reasoning text or measured reasoning tokens; a notice only when tokens > 0 without text.
import assert from 'node:assert/strict';
import {update} from '../web/message-renderer.js';
import {showsReasoningBlock, reasoningTokens} from '../web/message-reasoning.js';
class Node {
  constructor(tag='text',text=''){this.tag=tag;this.value=text;this.children=[];this.dataset={};this.style={};this.attributes={};}
  set textContent(value){this.value=String(value);this.children=[];}
  get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.value='';this.children=nodes;}
  querySelector(selector){return this.all().find(child=>child.className===selector.slice(1)) || null;}
  all(){return this.children.flatMap(child=>[child,...child.all()]);}
}
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>new Node('text',text)};
const render=message=>{const root=new Node('div');update(root,{createdAt:0,...message});return root;};
const block=root=>root.querySelector('.reasoning');

// 1. Thinking off: zero reasoning tokens and no text means no block at all.
let root=render({type:'assistant',text:'Plain answer',complete:true,timings:{reasoningTokens:0,completionTokens:5}});
assert.equal(block(root),null,'no block when tokens are 0');
assert.equal(root.querySelector('.answer').textContent,'Plain answer');
// 2. Without timings nothing is known about reasoning, so no block and no notice.
root=render({type:'assistant',text:'Plain answer',complete:true});
assert.equal(block(root),null,'no block without measured tokens');
assert.equal(root.all().some(node=>node.textContent.includes('reasoning tokens')),false);

// 3. Reasoning text produces a block with its content.
root=render({type:'assistant',text:'4503',complete:true,reasoning:'Multiply first.',timings:{reasoningTokens:9}});
assert.ok(block(root).textContent.includes('Multiply first.'));
assert.equal(root.querySelector('.answer').textContent,'4503');
root=render({type:'assistant',text:'<think>Check units</think>Answer',complete:true,reasoningPrefilled:true,timings:{reasoningTokens:0}});
assert.ok(block(root).textContent.includes('Check units'),'think markers still produce a block');

// 4. Tokens counted but no separable text: the notice carries the count.
root=render({type:'assistant',text:'Answer',complete:true,timings:{reasoningTokens:12}});
assert.ok(block(root).textContent.includes('12 reasoning tokens were generated'));
assert.ok(block(root).textContent.includes('no separate reasoning text'));

// 5. An unfinished message without text stays silent even when tokens were counted.
root=render({type:'assistant',text:'',complete:false,timings:{reasoningTokens:12}});
assert.equal(block(root),null,'no notice while streaming');

// Pure rules shared by the renderer.
assert.equal(reasoningTokens({}),null);
assert.equal(reasoningTokens({timings:{reasoningTokens:-1}}),null);
assert.equal(reasoningTokens({timings:{reasoningTokens:3}}),3);
assert.equal(showsReasoningBlock({complete:true,timings:{reasoningTokens:0}},[]),false);
assert.equal(showsReasoningBlock({complete:true,timings:{reasoningTokens:1}},[]),true);
assert.equal(showsReasoningBlock({complete:true},['text']),true);
console.log('Reasoning block checks passed: no block without reasoning, text block, count notice only when tokens > 0 without text');

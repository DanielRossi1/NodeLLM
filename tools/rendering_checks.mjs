import assert from 'node:assert/strict';
import {render} from '../web/message-markdown.js';
import {update} from '../web/message-renderer.js';
import {splitReasoning} from '../web/message-reasoning-split.js';
import { setGlobal } from './test_globals.mjs';
class Node {
  constructor(tag='text',text=''){this.tag=tag;this.value=text;this.children=[];this.dataset={};this.style={};this.attributes={};}
  setAttribute(name,value){this.attributes[name]=String(value);}
  set textContent(value){this.value=String(value);this.children=[];}
  get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.value='';this.children=nodes;}
  querySelector(selector){return this.all().find(child=>child.className===selector.slice(1)) || null;}
  all(){return this.children.flatMap(child=>[child,...child.all()]);}
}
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>new Node('text',text)};
let copied;
setGlobal('navigator', {clipboard:{writeText:async text=>{copied=text;}}});
const root=new Node('div');
const originalItalian='Ciao, è una prova: non tradurre il contenuto salvato. 🚀';
update(root,{type:'user',text:originalItalian});assert.equal(root.textContent,originalItalian);

render(root,'# Title\n**forte** e `inline`\n- primo\n- secondo\n```js\nprint("<script>alert(1)</script>")\n```\n[Link](https://example.com)\n[No](javascript:alert(1))\n[Local](http://192.168.1.1/admin)\n[Loop](http://[::1]/x)\n[Cgnat](http://100.64.0.1/x)\n[Doc](http://192.0.2.1/x)\n[Mapped](http://[::ffff:127.0.0.1]/x)\n<img src=x onerror=alert(1)>');
assert.ok(root.all().some(node=>node.tag==='h2'));
assert.equal(root.all().filter(node=>node.tag==='li').length,2);
assert.equal(root.all().filter(node=>node.tag==='a').length,1);
assert.ok(root.all().every(node=>!['img','script','iframe','style'].includes(node.tag)));
await root.all().find(node=>node.className==='code-copy').onclick();
assert.equal(copied,'print("<script>alert(1)</script>")');
assert.deepEqual(splitReasoning('<think>Private thought</think>**Answer**'),{reasoning:'Private thought',answer:'**Answer**'});
assert.deepEqual(splitReasoning('Thought</think>Answer',true),{reasoning:'Thought',answer:'Answer'});
assert.equal(splitReasoning('```html\n</think>\n```',true,true).reasoning,null);
assert.equal(splitReasoning('Final text',true,true).answer,'Final text');
assert.equal(splitReasoning('Still thinking',true,false).pending,true);
update(root,{type:'assistant',text:'<think>Thought</think>```js\nprint(42)\n```',complete:true});
root.querySelector('.reasoning').open=true;
update(root,{type:'assistant',text:'<think>Thought</think>Final answer',complete:true});
assert.equal(root.querySelector('.reasoning').open,true);
update(root,{type:'user',text:'<script>user</script>'});assert.equal(root.textContent,'<script>user</script>');
assert.equal(root.children.length,0);
update(root,{type:'user',text:'New',createdAt:1791939000000,attachments:[{id:'fixture',name:'<img onerror=alert(1)>',bytes:512}]});
assert.equal(root.all().find(node=>node.tag==='time').dateTime,new Date(1791939000000).toISOString());
assert.ok(root.all().every(node=>node.tag!=='img'));
root.querySelector('.message-time').open=true;update(root,{type:'user',text:'Changed',createdAt:1791939000000});assert.equal(root.querySelector('.message-time').open,true);
update(root,{type:'user',text:'Legacy'});assert.equal(root.querySelector('.message-time'),null);
assert.equal(splitReasoning('Unfinished thought',true,true,'LENGTH').interrupted,true);
update(root,{type:'assistant',text:'<think>unfinished',complete:true,finishReason:'LENGTH'});assert.ok(root.textContent.includes('Response stopped during reasoning'));
render(root,'*corsivo* e _altro_ ~~vecchio~~ **forte *annidato***\n> Citazione\n> **con enfasi**\n- padre\n  - figlio\n    3. nipote\n- altro\n\n| Name | Valore |\n| :--- | ---: |\n| `a|b` | 42 |\n| x\\|y | <script> |');
assert.equal(root.all().filter(node=>node.tag==='em').length,3);
assert.equal(root.all().filter(node=>node.tag==='del').length,1);
assert.equal(root.all().filter(node=>node.tag==='blockquote').length,1);
assert.equal(root.all().filter(node=>node.tag==='li').length,4);
assert.equal(root.all().filter(node=>node.tag==='td').length,4);
assert.equal(root.all().find(node=>node.tag==='td').textContent,'a|b');
assert.ok(root.all().some(node=>node.tag==='td' && node.textContent==='x|y'));
assert.ok(root.all().some(node=>node.tag==='th' && node.style.textAlign==='right' && node.attributes.scope==='col'));
assert.ok(root.all().every(node=>node.tag!=='script'));
assert.equal(root.all().find(node=>node.className==='markdown-table').tabIndex,0);
render(root,'| bad | table |\n| -- | --- |\n| literal | row |');assert.ok(root.all().every(node=>node.tag!=='table'));
const reasoningRoot = new Node('div');
update(reasoningRoot, {type:'assistant', text:'Done.', reasoning:'because reasons', complete:true, createdAt:Date.now()});
assert.equal(reasoningRoot.all().find(node=>node.className==='reasoning')?.open, true);
console.log('Rendering checks passed: safe Markdown/code/copy/links, no HTML execution, reasoning markers/prefill/final fallback, open state preserved');

update(root,{type:'assistant',text:'4503',reasoning:'<function name="unsafe">data only</function>',complete:true});
assert.equal(root.querySelector('.reasoning').textContent.includes('data only'),true);assert.ok(root.all().every(node=>node.tag!=='function'));
assert.ok(root.querySelector('.answer').textContent==='4503');
update(root,{type:'assistant',text:'Plain answer',complete:true});assert.equal(root.querySelector('.reasoning'),null);
update(root,{type:'error',text:'Interrupted',reasoning:'Known partial reasoning',reasoningTruncated:true});assert.ok(root.querySelector('.reasoning').textContent.includes('Partial view'));

render(root,'Il risultato di 237 * 19 è **4503**.');
assert.equal(root.textContent,'Il risultato di 237 * 19 è 4503.');assert.equal(root.all().filter(node=>node.tag==='strong').length,1);assert.equal(root.all().filter(node=>node.tag==='em').length,0);

update(root,{type:'assistant',text:'Partial 🚀',jobState:'RUNNING',complete:false});
assert.ok(!root.textContent.includes('not sent again'));
update(root,{type:'assistant',text:'Partial 🚀',jobState:'INTERRUPTED',complete:false});
assert.ok(root.textContent.includes('Partial 🚀') && root.textContent.includes('Response interrupted'));
assert.ok(root.textContent.includes('not sent again'));
console.log('Job state rendering checks passed: partial retained, terminal interruption visible, no raw state or replay');
update(root,{type:'assistant',text:'A partial final answer',complete:true,finishReason:'LENGTH'});
assert.ok(root.textContent.includes('token limit'),'A token-limited final answer must visibly explain its truncation');
assert.equal(root.querySelector('.answer').textContent,'A partial final answer','The display notice must not become answer content');
update(root,{type:'assistant',text:'Complete final answer',complete:true,finishReason:'STOP'});assert.ok(!root.textContent.includes('token limit'));
update(root,{type:'assistant',text:'<think>plan</think>Same line\nSame line',complete:true,finishReason:'REPETITION'});
assert.ok(root.textContent.includes('kept repeating'),'A repetition stop must explain why the answer ended');assert.ok(!root.querySelector('.answer').textContent.includes('kept repeating'));
console.log('Final truncation notice checks passed: actual LENGTH and REPETITION visible, STOP unaffected and diagnostic outside answer');

const partialSource='**Result**\n- one\n- two\n```js\nconsole.log("<img src=x onerror=bad()>");\n```\n$x+1$';
const partialRun={type:'error',runId:'00000000-0000-4000-8000-000000000002',complete:false,outputStarted:true,
  text:partialSource,reasoning:'Kept reasoning',reasoningTruncated:true};
update(root,partialRun);
assert.equal(root.dataset.partialResponse,'true');
assert.equal(root.all().filter(node=>node.className==='code-block').length,1);
assert.equal(root.all().filter(node=>node.tag==='li').length,2);
assert.equal(root.all().filter(node=>node.className?.includes('math-expression')).length,1);
assert.ok(root.querySelector('.reasoning').textContent.includes('Kept reasoning'));
assert.ok(root.querySelector('.reasoning').textContent.includes('Partial view'));
assert.ok(root.all().every(node=>!['img','script','iframe'].includes(node.tag)));
await root.all().find(node=>node.className==='code-copy').onclick();
assert.equal(copied,'console.log("<img src=x onerror=bad()>");');
assert.equal(partialRun.text,partialSource,'Rendering never rewrites the saved source');
update(root,{type:'error',text:'**Literal diagnostic**'});
assert.equal(root.dataset.partialResponse,'false');assert.equal(root.querySelector('.answer'),null);
assert.equal(root.textContent,'**Literal diagnostic**');
update(root,{...partialRun,text:'Unfinished internal thought',reasoning:'',reasoningPrefilled:true});
assert.ok(root.querySelector('.reasoning').textContent.includes('Reasoning interrupted'));
assert.ok(!root.querySelector('.answer').textContent.includes('Unfinished internal thought'));
update(root,{...partialRun,outputStarted:false,text:'Waiting…',reasoning:''});
assert.equal(root.dataset.partialResponse,'false');assert.equal(root.querySelector('.answer'),null);
console.log('Terminal partial rendering checks passed: safe code/list/math/reasoning retained, source unchanged, diagnostics literal');

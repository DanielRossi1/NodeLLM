import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
import {resolve} from 'node:path';

// Actual editor and list; only the cache estimator and API are synthetic boundaries.
class Element {
  constructor(tag){Object.assign(this,{tagName:tag,children:[],dataset:{},listeners:{},open:false,value:'',textContent:''});}
  append(...nodes){for(const node of nodes){if(node.parent)node.parent.children=node.parent.children.filter(n=>n!==node);node.parent=this;this.children.push(node);}}
  replaceChildren(...nodes){for(const node of this.children)node.parent=null;this.children=[];this.append(...nodes);}
  querySelector(tag){return nodes(this).slice(1).find(node=>node.tagName===tag)??null;}
  setAttribute(){} addEventListener(type,listener){this.listeners[type]=listener;}
  dispatchEvent(event){this.listeners[event.type]?.(event);}
  get isConnected(){return this.connected||!!this.parent?.isConnected;}
  contains(node){return node===this||this.children.some(child=>child.contains(node));}
  focus(){} setSelectionRange(){}
}
const nodes=root=>[root,...root.children.flatMap(nodes)];
const context=vm.createContext({console,Event:class{constructor(type){this.type=type;}},CustomEvent:class{constructor(type){this.type=type;}},
 document:{createElement:tag=>new Element(tag),createTextNode:text=>Object.assign(new Element('text'),{textContent:text})},window:{dispatchEvent(){}}});
let dirty=true;
const modules=new Map();
async function get(name){
 if(modules.has(name))return modules.get(name);
 const module=name==='model-cache.js'?new vm.SyntheticModule(['controls'],function(){this.setExport('controls',()=>({cache:{value:'F16'},valueCache:{value:''},changed:()=>dirty,rebase(){}}));},{context}):
  new vm.SourceTextModule(await readFile(resolve(process.argv[2]||'web',name),'utf8'),{context,identifier:name});
 modules.set(name,module);return module;
}
const library=await get('model-library.js');await library.link(spec=>get(spec.replace('./','')));await library.evaluate();
const root=Object.assign(new Element('div'),{connected:true}),calls=[];
const descriptor={quantization:'Q4',declaredInputs:['text'],architecture:'fixture'};
const models=['a','b'].map(id=>({id,displayName:id,bytes:1024,descriptor,sha256:'fixture'}));
const preset={contextSize:2048,threads:2,systemPrompt:'Original',generation:{maximumTokens:128}};
const client=async(path,options={})=>{calls.push({path,method:options.method||'GET'});return structuredClone(preset);};
const options={client,active:()=>true,working:false,action:(label,onclick)=>Object.assign(new Element('button'),{textContent:label,onclick}),send(){throw Error('Unexpected model action');}};
let state={models,active:'b'};
const draw=active=>{state={...state,active};library.namespace.render(root,state,options);};
const editor=()=>nodes(root).find(n=>n.className==='model-preset'&&n.dataset.modelId==='a');
const form=()=>nodes(editor()).find(n=>n.tagName==='form');
const button=()=>nodes(form()).find(n=>n.type==='submit');
draw('b');editor().open=true;await editor().ontoggle();
const originalEditor=editor(),prompt=nodes(form()).find(n=>n.tagName==='textarea');prompt.value='Keep my edits';
let transitions=0;
for(const [loaded,changed,label] of [['a',true,'Save and reload model'],['b',true,'Save preset'],['a',false,'Save preset'],['b',false,'Save preset'],['a',true,'Save and reload model']]){
 dirty=changed;draw(loaded);transitions++;
 assert.equal(editor(),originalEditor);assert.equal(prompt.value,'Keep my edits');assert.equal(button().textContent,label);
 assert.equal(calls.filter(c=>c.method==='GET'&&!c.path.endsWith('/context-choice')).length,1);assert(!calls.some(c=>c.method==='PUT'||c.path.endsWith('/load')),'Refreshing only updates the label');
}
await form().onsubmit({preventDefault(){}});
assert.equal(calls.filter(c=>c.method==='PUT').length,1);assert.equal(calls.filter(c=>c.path.endsWith('/load')).length,1);
draw('b');await form().onsubmit({preventDefault(){}});
assert.equal(calls.filter(c=>c.method==='PUT').length,2);assert.equal(calls.filter(c=>c.path.endsWith('/load')).length,1);
// Storage streaming and automatic threads are always present; the threads status sits next to the toggle.
const byId=id=>nodes(form()).find(n=>n.id===id);
assert(byId('preset-a-streaming'),'streaming checkbox is rendered');
assert(byId('preset-a-automatic-threads'),'automatic threads toggle is rendered');
assert(byId('preset-a-threads-status'),'threads status region is rendered');
assert.match(byId('preset-a-threads-status').children[0].textContent,/^Threads: manual/,'manual threads are described, with no Re-tune');
assert(!nodes(byId('preset-a-threads-status')).some(n=>n.textContent==='Re-tune threads'),'no Re-tune while manual');
// Context captions say which value is in use, and the automatic toggle updates them.
const captionFor=id=>nodes(form()).find(n=>n.tagName==='label'&&n.htmlFor===id);
assert.equal(captionFor('preset-a-contextSize').textContent,'Context (tokens)');
byId('preset-a-automatic').checked=true;byId('preset-a-automatic').listeners.change();
assert.equal(captionFor('preset-a-contextSize').textContent,'Manual context (tokens; used only when Automatic is off)');
byId('preset-a-automatic').checked=false;byId('preset-a-automatic').listeners.change();
assert.equal(captionFor('preset-a-contextSize').textContent,'Context (tokens)');
console.log(`Preset refresh checks passed: ${transitions} loaded/dirty transitions, one lazy fetch, retained edits, explicit save/reload matches label`);

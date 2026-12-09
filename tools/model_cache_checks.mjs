import assert from 'node:assert/strict';
import {controls,automaticText} from '../web/model-cache.js';
class Element {
  children=[];listeners={};isConnected=true;value='';
  append(...items){this.children.push(...items)}
  replaceChildren(...items){this.children=items;this.textContent=''}
  setAttribute(){}
  addEventListener(name,fn){this.listeners[name]=fn}
  dispatchEvent(event){this.listeners[event.type]?.(event)}
}
globalThis.document={createElement:()=>new Element()};
let timers=new Map(),counter=0;globalThis.setTimeout=fn=>{timers.set(++counter,fn);return counter};globalThis.clearTimeout=id=>timers.delete(id);
const tick=()=>{const [id,fn]=timers.entries().next().value;timers.delete(id);return fn()};
const form=new Element(),inputs=Object.fromEntries(['contextSize','threads','maximumTokens'].map(key=>[key,new Element()]));
inputs.contextSize.value='2048';inputs.threads.value='4';inputs.maximumTokens.value='512';
let resolveOld,resolveNew,fail=false,requests=[];
const control=controls(form,'id',{contextSize:2048,threads:4,kvCache:'F16'},inputs,async(path,options)=>{
  if(path.endsWith('/kv-formats'))return {context:2048,formats:[{format:'F16',supported:true,fitsRam:true,kvBytesCurrent:1,recommended:true}]};
  requests.push(JSON.parse(options.body));if(fail)throw Error('RAM unavailable');
  return new Promise(resolve=>requests.length===1?resolveOld=resolve:resolveNew=resolve);
},()=>true,{architecture:'llama',keyDimensions:64,valueDimensions:64,contextLength:8192});
const preview=form.children.at(-1),old=tick();
assert.equal(inputs.contextSize.max,8192);assert.equal(inputs.maximumTokens.max,2047);assert.equal(control.changed(),false);
inputs.contextSize.value='4096';control.cache.value='Q8_0';inputs.contextSize.listeners.input();const next=tick();
assert.equal(preview.children.length,0,'Changing a setting clears the stale verdict immediately');
const memory={weightsBytes:100,kvBytes:10,estimatedRequiredBytes:150,ramAvailableBytes:200,contextSize:4096,kvCache:'Q8_0'};
resolveNew(memory);await next;assert.match(preview.children[0].textContent,/Likely/);
resolveOld({...memory,estimatedRequiredBytes:1000});await old;assert.match(preview.children[0].textContent,/Likely/,'Late response must not replace current preview');
assert.deepEqual(requests.map(row=>row.kvCache),['F16','Q8_0']);assert(control.changed());
fail=true;inputs.contextSize.listeners.input();await tick();assert.equal(preview.children.length,0);assert.equal(preview.textContent,'RAM unavailable');
// Regression: the saved values become the baseline, and the automatic-threads toggle counts as a change.
const threadForm=new Element(),threadInputs=Object.fromEntries(['contextSize','threads','maximumTokens','automaticThreads'].map(key=>[key,new Element()]));Object.assign(threadInputs.contextSize,{value:'2048'});Object.assign(threadInputs.threads,{value:'4'});Object.assign(threadInputs.maximumTokens,{value:'512'});threadInputs.automaticThreads.checked=false;
const threadControl=controls(threadForm,'id2',{contextSize:2048,threads:4,kvCache:'F16',automaticThreads:false},threadInputs,async(path)=>path.endsWith('/kv-formats')?{formats:[]}:({}),()=>true,{architecture:'llama',keyDimensions:64,valueDimensions:64,contextLength:8192});
threadInputs.automaticThreads.checked=true;assert(threadControl.changed(),'toggling automatic threads is a change');
threadControl.rebase();assert.equal(threadControl.changed(),false,'after a save the baseline is refreshed');
threadInputs.threads.value='6';assert(threadControl.changed());threadControl.rebase();assert.equal(threadControl.changed(),false);
assert.match(automaticText({fits:true,streamed:true,contextSize:32768,maximumTokens:16384,freeBytes:3<<30,ramLimited:false}),/weights streamed from storage/);
assert.match(automaticText({fits:true,streamed:false,contextSize:8192,maximumTokens:4096,freeBytes:3<<30,ramLimited:true}),/weights fully in RAM/);
assert.match(automaticText({fits:false,contextSize:2048,maximumTokens:1024}),/not enough free RAM/);
console.log('KV preview checks passed: live context/precision, current input budget, stale response rejection and failed estimate cleared');

import assert from 'node:assert/strict';
import {renderFormats,optionLabel,fitBadge} from '../web/model-kv-formats.js';
import {controls} from '../web/model-cache.js';
class Element {
  children=[];listeners={};isConnected=true;value='';textContent='';disabled=false;
  append(...items){this.children.push(...items)}
  replaceChildren(...items){this.children=items}
  setAttribute(){}
  addEventListener(name,fn){this.listeners[name]=fn}
  dispatchEvent(event){this.listeners[event.type]?.(event)}
}
globalThis.document={createElement:()=>new Element()};
const row=(format,extra={})=>({format,supported:true,reason:null,kvBytesCurrent:20971520,fitsRam:true,fitsWithLessContext:false,maximumContextTokens:4096,recommended:false,...extra});
const result={context:2048,recommended:'Q8_0',formats:[
  row('F16',{fitsRam:false,fitsWithLessContext:true,maximumContextTokens:1024}),
  row('Q8_0',{recommended:true,kvBytesCurrent:11534336}),
  row('Q4_0',{kvBytesCurrent:6291456}),
  row('IQ4_NL',{supported:false,reason:'Head width 100 is not a multiple of the 32-element IQ4_NL block.',kvBytesCurrent:null,fitsRam:null})]};
// Labels: size, fit badge and recommendation; unsupported rows say why.
assert.equal(fitBadge(result.formats[0]),'Fits up to 1024 tokens');
assert.equal(fitBadge(row('X',{fitsRam:null})),'Fit unknown');
assert.match(optionLabel(result.formats[1],2048),/^Q8_0 — KV 11 MiB at 2048 tokens · Fits · Recommended$/);
assert.match(optionLabel(result.formats[3],2048),/unavailable: Head width 100/);
// Selector: unsupported formats are disabled, the saved choice is kept, and a refused saved format yields a warning.
const select=new Element();select.value='Q8_0';
let warning=renderFormats(select,result,'Q8_0');
assert.equal(warning,'');assert.equal(select.value,'Q8_0');
assert.deepEqual(select.children.map(o=>o.value),['F16','Q8_0','Q4_0','IQ4_NL']);
assert.equal(select.children[3].disabled,true);assert.equal(select.children[1].disabled,false);
select.value='IQ4_NL';warning=renderFormats(select,result,'IQ4_NL');
assert.match(warning,/Saved IQ4_NL cannot be used.*Loading uses Q8_0 \(recommended\).*unchanged until you save/);
assert.equal(select.value,'IQ4_NL',"the saved choice is still selected, not silently replaced");
// Controls: the preview requests formats for the context and the saved choice is never rewritten by rendering.
const form=new Element(),inputs=Object.fromEntries(['contextSize','threads','maximumTokens'].map(key=>[key,new Element()]));
inputs.contextSize.value='2048';inputs.threads.value='4';inputs.maximumTokens.value='512';
const paths=[];let timers=[];globalThis.setTimeout=fn=>{timers.push(fn);return timers.length};globalThis.clearTimeout=()=>{};
const preset={contextSize:2048,threads:4,kvCache:'IQ4_NL'};
const control=controls(form,'id',preset,inputs,async(path,options)=>{
  paths.push(path);
  if(path.endsWith('/kv-formats'))return result;
  return {weightsBytes:1,kvBytes:1,estimatedRequiredBytes:2,ramAvailableBytes:3,contextSize:2048,kvCache:'IQ4_NL'};
},()=>true,{architecture:'llama'});
const flush=async()=>{for(let i=0;i<10;i++)await Promise.resolve()};
timers.shift()();await flush();
assert(paths.includes('/api/admin/models/id/kv-formats'));
const warningNode=form.children[5]; // label, K select, V label, V select, hint, warningassert.match(warningNode.textContent,/Saved IQ4_NL cannot be used/);
assert.equal(control.cache.value,'IQ4_NL');assert.equal(preset.kvCache,'IQ4_NL');
console.log('KV format selector checks passed: labels, disabled unsupported rows, saved-choice warning and no silent rewrite');

import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {append} from '../web/model-variants.js';
import {estimates,apply} from '../web/model-fit.js';
import {assessment,render} from '../web/model-memory.js';
class Element {
 children=[];dataset={};isConnected=true;textContent='';
 append(...items){this.children.push(...items);}
 replaceChildren(...items){this.children=items;this.textContent='';}
 setAttribute(){}
 querySelector(){return this.children.find(n=>Object.hasOwn(n.dataset,'fitLabel'));}
}
globalThis.document={createElement:()=>new Element(),createTextNode:text=>Object.assign(new Element(),{textContent:text})};
assert.equal(assessment({fit:'LOADED',estimatedRequiredBytes:1000,ramAvailableBytes:1}).state,'LOADED');
assert.equal(assessment({fit:'AFTER_UNLOAD',estimatedRequiredBytes:1000,ramAvailableBytes:1}).state,'AFTER_UNLOAD');
assert.equal(assessment({fit:'REDUCE_CONTEXT',maximumContextTokens:4096,estimatedRequiredBytes:1000,ramAvailableBytes:1}).state,'REDUCE_CONTEXT');
const root=new Element(),queued=[];let count=0,fail=false;
const controller=append(root,{path:'model.gguf',bytes:100,supported:true},'repo','rev',{maximumModelBytes:1000,defaultContextSize:2048},async()=>{
 count++;if(fail)throw Error('network unavailable');
 return {memory:{contextSize:2048,weightsBytes:100,kvBytes:10,estimatedBaseBytes:110,runtimeReserveBytes:50,estimatedRequiredBytes:160,ramAvailableBytes:count===1?1000:120}};
},()=>true,async()=>{},task=>queued.push(task));
const card=root.children[0],info=card.children.at(-1).children[1],button=card.children[3].children[0];
const panel=card.children.at(-1),information=card.children[3].children[1];
assert.equal(information.textContent,'Info');assert.equal(panel.hidden,true);
information.onclick();assert.equal(panel.hidden,false);assert.equal(count,0,'Info never starts a download or metadata request');
const contents=node=>node.textContent+node.children.map(contents).join(' ');
assert.match(contents(panel),/Repository:\s+repo/);assert.match(contents(panel),/License:\s+Not declared/);
assert.match(contents(panel),/Expected SHA-256:\s+Not published/);
information.onclick();assert.equal(panel.hidden,true);
assert.equal(card.dataset.fit,'PENDING');assert.equal(button.disabled,true);assert.equal(count,0);
await queued.shift()();assert.equal(card.dataset.fit,'LIKELY_FITS');assert.equal(button.disabled,false);
await controller.refresh();assert.equal(card.dataset.fit,'INSUFFICIENT','Shading must follow a current calculation');
fail=true;await controller.refresh();assert.equal(info.children.length,0);assert.equal(card.dataset.fit,'UNKNOWN','Failed refresh clears old shading');assert.equal(button.textContent,'Download without estimate');
apply(card,{estimatedRequiredBytes:1000,ramAvailableBytes:1},{loaded:true});assert.equal(card.dataset.fit,'LOADED','Already loaded is separate from new-load fit');
let active=true,running=0,max=0,started=0;const finish=[],schedule=estimates(()=>active);
for(let n=0;n<6;n++)schedule(async()=>{started++;max=Math.max(max,++running);await new Promise(resolve=>finish.push(resolve));running--;});
await new Promise(r=>setImmediate(r));assert.equal(started,2);assert.equal(max,2);
active=false;finish.forEach(fn=>fn());await new Promise(r=>setImmediate(r));assert.equal(started,2,'Leaving the catalog stops queued metadata requests');
assert.equal(assessment({fit:'FITS_WITH_STREAMING',weightsBytes:3000,ramAvailableBytes:1000,estimatedRequiredBytes:800}).state,'FITS_WITH_STREAMING');
assert.equal(assessment({fit:'FITS_WITH_STREAMING',weightsBytes:3000,ramAvailableBytes:1000}).label,'Fits with storage streaming (slow)');
assert.equal(assessment({weightsBytes:3000,ramAvailableBytes:1000,estimatedBaseBytes:10,runtimeReserveBytes:5}).state,'INSUFFICIENT','Without the streaming verdict, weights above RAM stay insufficient');
// Regression: the engine's own verdict is shown as sent; the local rules only apply when no verdict is present.
assert.equal(assessment({fit:'LIKELY_FITS',weightsBytes:1000,ramAvailableBytes:10}).state,'LIKELY_FITS','server verdict wins over local rules');
assert.equal(assessment({fit:'INSUFFICIENT',estimatedRequiredBytes:1,ramAvailableBytes:100}).label,'Not enough available RAM');
assert.equal(assessment({fit:'UNKNOWN',estimatedRequiredBytes:1,ramAvailableBytes:100}).state,'UNKNOWN');
console.log('RAM fit checks passed: automatic bounded estimates, fresh RAM, insufficient shading, unknown on failure, loaded distinction and cancellation');
// Regression (24 Nov): a switch to another model shows the RAM its unload frees, and the note names the loaded model's release.
const element=tag=>({tag,children:[],className:'',textContent:'',append(...items){this.children.push(...items);},replaceChildren(...items){this.children=items;this.textContent='';}});
globalThis.document={createElement:element};
const textOf=node=>node.textContent+node.children.map(textOf).join(' ');
const mib=2**20;
const switching=element('div');
render(switching,{fit:'INSUFFICIENT',contextSize:2048,weightsBytes:2614*mib,kvBytes:100*mib,runtimeReserveBytes:512*mib,ramAvailableBytes:1403*mib,
  switchFrom:'MiniCPM5 2.6B',switchReleasedBytes:1064*mib,ownCreditBytes:1064*mib,maximumContextTokens:0,note:'Switch estimate.'});
assert.match(textOf(switching),/RAM available at this estimate 1403\.0 MiB/);
assert.match(textOf(switching),/Includes freed by unloading MiniCPM5 2\.6B ~1064\.0 MiB/);
assert.doesNotMatch(textOf(switching),/Held by this instance/,'a switch is not described as the reload of the same instance');
const reloading=element('div');
render(reloading,{fit:'LIKELY_FITS',contextSize:2048,weightsBytes:1000*mib,kvBytes:10*mib,runtimeReserveBytes:512*mib,ramAvailableBytes:900*mib,ownCreditBytes:1010*mib,note:'Reload estimate.'});
assert.match(textOf(reloading),/Held by this instance \(counted for reload\) 1010\.0 MiB/);
assert.doesNotMatch(textOf(reloading),/Includes freed by unloading/);
// The refusal text sits in its own padded row, clear of the absolutely positioned Load button.
assert.match(readFileSync(new URL('../web/models.css',import.meta.url),'utf8'),/\.model-library-row>\.model-row-note\{padding-right:88px\}/);
console.log('Switch RAM estimate checks passed: freed RAM of the unloaded model is labelled, reloads keep their own credit, refusal text is padded clear of Load');

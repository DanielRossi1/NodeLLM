// Regression (23 November, phone): the loaded model's held memory is credited on every memory panel; the row is shown from the API payload.
import assert from 'node:assert/strict';
import {render} from '../web/model-memory.js';
class Element {
 children=[];dataset={};isConnected=true;textContent='';
 append(...items){this.children.push(...items);}
 replaceChildren(...items){this.children=items;this.textContent='';}
 setAttribute(){}
}
globalThis.document={createElement:()=>new Element(),createTextNode:text=>Object.assign(new Element(),{textContent:text})};
const contents=node=>node.textContent+node.children.map(contents).join(' ');
const MiB=2**20;
// Field names and values as ModelFit.assess serialises them for the phone's loaded MiniCPM5 (weights and KV in MiB).
const payload={weightsBytes:1489*MiB,kvBytes:1260*MiB,estimatedBaseBytes:2749*MiB,contextSize:32768,ramAvailableBytes:2003*MiB,
 exceedsAvailable:false,metadataVerified:true,note:'Reload estimate for the loaded model: its own weights and KV buffers count as released before the new load.',
 runtimeReserveBytes:512*MiB,estimatedRequiredBytes:3261*MiB,fit:'LOADED',kvCache:'F16',maximumContextTokens:32768,
 measuredWeights:false,streamed:false,ownCreditBytes:1489*MiB,budgetBytes:3492*MiB,alreadyLoaded:true,residentKvBytes:0,assessmentScope:'CURRENT_LOADED_CONFIGURATION'};
const root=new Element();
render(root,payload);
const text=contents(root);
assert.match(text,/Held by this instance \(counted for reload\)\s*1489\.0 MiB/);
assert.doesNotMatch(text,/Too little free RAM for a reload now/,'the reload verdict uses the credited budget');
assert.match(text,/If reloaded now, free RAM allows\s*32768 tokens/);
// Without a credit (new load, or nothing held) the row is absent rather than shown as zero.
const fresh=new Element();
render(fresh,{...payload,fit:'LIKELY_FITS',ownCreditBytes:0,maximumContextTokens:4096});
assert.doesNotMatch(contents(fresh),/Held by this instance/);
console.log('Model credit checks passed: held row and reload ceiling from the API payload shape');

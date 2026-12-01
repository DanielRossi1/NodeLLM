import assert from 'node:assert/strict';
import * as draft from '../web/chat-draft.js';
const id='12345678-1234-1234-1234-123456789abc';
let item={id,version:1,title:'Quiet',parameters:{temperature:0.2,maximumTokens:64}};
await draft.receive({text:'A literal draft',presetId:id},{client:async()=>structuredClone(item),busy:()=>false,navigate(){},confirmReplace:()=>true});
// The same owner edits the saved preset while the draft remains on another page.
item={...item,version:2,parameters:{...item.parameters,temperature:0.9}};
let admitted=0,effective;
function admit(body){
  if(body.presetVersion!==undefined && body.presetVersion!==item.version)return {status:409};
  admitted++;effective={...item.parameters,...body.parameters};return {status:202};
}
const result=admit({parameters:{thinkingEffort:'auto'},...draft.request([])});
assert.equal(result.status,409,'Reject unseen defaults before admitting a job');
assert.equal(admitted,0,'Stale selection must never enter the queue with new hidden parameters');
assert.equal(effective,undefined);
draft.clear();
console.log('Preset revision checks passed: edited defaults rejected before admission without sending or mutating preferences');

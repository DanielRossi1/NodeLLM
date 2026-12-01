import assert from 'node:assert/strict';
import { ConversationSession } from '../web/conversation-session.js';
let admitted;
const calls = [];
const delayed = new ConversationSession(async (path,options) => { calls.push({path,method:options?.method}); if (path === '/api/conversations/runs') return new Promise(resolve => { admitted = resolve; }); return {cancelled:true}; });
const submission = delayed.submit({messages:[{role:'user',content:'test'}]});
await delayed.cancel(); admitted({id:'pending'}); await submission;
assert.deepEqual(calls.at(-1),{path:'/api/conversations/runs/pending',method:'DELETE'});
globalThis.location = {origin:'https://nodellm.local'};
const nativeCalls = [];
const native = new ConversationSession(async (path,options) => {
  nativeCalls.push({path,options});
  if(path==='/api/tools/runs/tool')return {id:'tool',tool:'code.execute',arguments:{code:'print(42)'},state:'WAITING_APPROVAL'};
  if(path.startsWith('/api/admin/'))return {approved:true};
  return {state:'WAITING_APPROVAL',activeTool:'tool'};
},'conversation');
await native.read();assert.equal(nativeCalls.length,1); // No modal blocks live rendering.
await assert.rejects(native.approve('tool',true,{name:'code.execute',arguments:{code:'forged'}}),/changed/);
await native.approve('tool',true,{name:'code.execute',arguments:{code:'print(42)'}});
assert.deepEqual(JSON.parse(nativeCalls.find(call=>call.path.startsWith('/api/admin/')).options.body),{allow:true});
await assert.rejects(native.approve('stale',true),/no longer waiting/);
native.cancelRequested=true;await assert.rejects(native.approve('tool',true),/active/);
globalThis.location = {origin:'https://192.0.2.10:8080'};
const remoteCalls = [];
const remote = new ConversationSession(async path => { remoteCalls.push(path); return {state:'WAITING_APPROVAL',activeTool:'tool'}; },'remote');
assert.equal((await remote.read()).state,'WAITING_APPROVAL'); assert.deepEqual(remoteCalls,['/api/conversations/runs/remote']);
await assert.rejects(remote.approve('tool',true),/phone/);
console.log('Conversation UI checks passed: captured cancellation, native immutable approval, remote waits without gaining master access');

import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as chat from '../web/chat.js';
const id='12345678-1234-1234-1234-123456789abc',user={type:'user',text:'Original',createdAt:1000};
const partial={type:'assistant',text:'Saved partial 🚀',outputStarted:true,complete:false,jobId:id,jobState:'RUNNING',createdAt:2000};
globalThis.document={querySelector:()=>null};globalThis.window={dispatchEvent(){}};
let stored=[user,{...partial}],mode='completed',reads=0,calls=[],pendingRead;
const json=(value,status=200)=>new Response(JSON.stringify(value),{status});
globalThis.fetch=async(path,options)=>{
  calls.push({path,method:options.method||'GET',key:options.headers.Authorization});
  if(path==='/api/session')return json({userId:'recovery-user'});
  if(path==='/api/profile')return json({historyEnabled:true});
  if(path==='/api/chats/saved/branches')return json({branches:[]});
  if(path==='/api/chats/saved'){
    if(options.method==='PUT'){stored=JSON.parse(options.body).messages;return json({id:'saved'});}
    return json({id:'saved',title:'Recovery',messages:stored});
  }
  if(path===`/api/jobs/${id}`){
    if(options.method==='DELETE')return json({cancelled:true});
    reads++;
    if(mode==='missing')return json({message:'Unavailable',code:'JOB_NOT_FOUND'},404);
    if(mode==='offline')throw Error('Offline');
    if(mode==='pending')return new Promise(resolve=>{pendingRead=resolve;});
    return json({state:'COMPLETED',output:'Saved partial 🚀 done',outcome:{reason:'STOP'}});
  }
  throw Error(`Unexpected restore request ${path}`);
};
const done=async()=>{for(let i=0;i<50&&chat.busy();i++)await new Promise(resolve=>setImmediate(resolve));assert.equal(chat.busy(),false);};
await api.connect('original-key');await chat.open('saved');await done();
assert.equal(reads,1);assert.equal(stored[1].jobId,id);assert.equal(stored[1].text,'Saved partial 🚀 done');assert.equal(stored[1].complete,true);
assert.equal(calls.some(call=>call.method==='POST'),false,'Restore never re-admits a prompt');
await chat.reset();stored=[user,{...partial}];mode='missing';await chat.open('saved');await done();
assert.equal(stored[1].text,partial.text);assert.equal(stored[1].jobState,'INTERRUPTED');assert.equal(stored[1].complete,false);
const missingReads=reads;await chat.open('saved');await done();assert.equal(reads,missingReads,'An unavailable job is not reopened repeatedly');
await chat.reset();stored=[user,{...partial}];mode='offline';await chat.open('saved');await done();
assert.equal(stored[1].jobState,'RUNNING');assert.equal(stored.filter(row=>row.type==='error').length,1);
await chat.open('saved');await done();assert.equal(stored.filter(row=>row.type==='error').length,1,'Repeated offline reopen has one error record');
mode='completed';await chat.open('saved');await done();assert.equal(stored[1].complete,true);assert.equal(stored[1].text,'Saved partial 🚀 done');
await chat.reset();stored=[user,{...partial}];mode='pending';await chat.open('saved');await new Promise(resolve=>setImmediate(resolve));
assert.equal(chat.busy(),true);await chat.reset();await api.connect('new-key');pendingRead(json({state:'COMPLETED',output:'Late output'}));await new Promise(resolve=>setImmediate(resolve));
assert.equal(stored[1].text,partial.text,'Late restore cannot overwrite another conversation');
assert.equal(calls.filter(call=>call.path===`/api/jobs/${id}`&&call.method==='DELETE').at(-1).key,'Bearer original-key');
assert.equal(calls.filter(call=>call.path===`/api/jobs/${id}`).some(call=>call.method==='POST'),false);
assert.equal(calls.filter(call=>call.method==='PUT').every(call=>call.key==='Bearer original-key'),true);
await chat.reset();stored=[user,{type:'error',text:'Preserved invalid diagram source',outputStarted:true,complete:false,runId:id}];
const beforeKnownFailure=calls.length;await chat.open('saved');await done();
assert.equal(calls.slice(beforeKnownFailure).some(call=>call.path.startsWith('/api/conversations/runs/')),false,'A known failed conversation is inert on reopen');
assert.equal(calls.slice(beforeKnownFailure).some(call=>call.method==='POST'),false);
// A final answer the server could not save: the owner sees the persistence notice once, after the answer.
const recovery=await import('../web/chat-recovery.js');
const unsaved=[];const unsavedResult={state:'COMPLETED',output:'Done',persistenceError:'Result not saved to disk'};
recovery.finish(unsaved,{type:'assistant',text:'Done',runId:id},unsavedResult);
recovery.finish(unsaved,{type:'assistant',text:'Done',runId:id},unsavedResult);
assert.equal(unsaved.filter(row=>row.type==='error'&&row.text==='Result not saved to disk').length,1,'The notice appears once');
await chat.reset();api.disconnect();
console.log('Chat recovery checks passed: same-ID completion, saved partial on missing job, no repeat reads/replay, offline retry/error dedup, reset and identity isolation');

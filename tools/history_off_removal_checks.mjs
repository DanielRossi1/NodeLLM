import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as history from '../web/chat-history.js';
import {without} from '../web/chat-exchange.js';
globalThis.window={dispatchEvent(){}};
const persisted=[{type:'user',text:'Saved question'},{type:'assistant',text:'Saved answer',runId:'old-run',complete:true}];
const unsaved=[{type:'user',text:'Private new question'},{type:'assistant',text:'Private new answer',runId:'new-run',complete:true}];
let rows=structuredClone(persisted),enabled=false,version=1,edited=false;const calls=[];
const json=value=>new Response(JSON.stringify(value));
globalThis.fetch=async(path,options)=>{
  const body=options.body?JSON.parse(options.body):null;calls.push({path,method:options.method,body});
  if(path==='/api/session')return json({userId:'test'});
  if(path==='/api/profile')return json({historyEnabled:enabled});
  if(path.endsWith('/branches'))return json({branches:[]});
  if(path.includes('/rows/'))return json({messages:rows,version});
  if(path==='/api/chats/test')return json({id:'test',title:'Saved',paged:true,version,contextEdited:edited});
  if(path.endsWith('/detach')){assert.equal(body.expectedVersion,version);edited=true;return json({version:++version,contextEdited:true});}
  if(path.endsWith('/remove')){assert.equal(body.expectedVersion,version);rows=without(rows,body.index);edited=true;return json({version:++version,contextEdited:true});}
  if(path.endsWith('/messages')){assert.equal(enabled,true,'New private text must never be archived while history is off');rows.push(...body.messages);return json({version:++version});}
  if(options.method==='PATCH'){
    assert.equal(enabled,true);const old=rows[Number(path.split('/').at(-1))];old.text=old.text.slice(0,body.offset)+body.text;
    for(const [key,value]of Object.entries(body.changes))value===null?delete old[key]:old[key]=value;
    return json({version:++version});
  }
  throw Error(path);
};
await api.connect('owner');
let loaded=await history.load('test');
const local=await history.remove([...loaded,...unsaved],3);
assert.deepEqual(local,persisted);assert.deepEqual(rows,persisted);assert.equal(history.contextEdited(),true);
assert.equal(calls.filter(call=>call.path.endsWith('/remove')).length,0);
assert.equal(calls.filter(call=>call.path.endsWith('/detach')).length,1);
await history.load('test');assert.equal(history.contextEdited(),true);
// Remove a saved exchange while retaining a later, private unsaved exchange.
loaded=await history.load('test');const remaining=await history.remove([...loaded,...unsaved],0);
assert.deepEqual(remaining,unsaved);assert.deepEqual(rows,[]);
assert.equal(calls.filter(call=>call.path.endsWith('/messages')).length,0);
enabled=true;await history.save(remaining);assert.deepEqual(rows,unsaved,'Previously unsaved remaining messages must be saved once, at the correct indices');
loaded=await history.load('test');assert.equal(history.contextEdited(),true);assert.deepEqual(loaded,unsaved);
// An unsaved answer belonging to the final saved question is removed with that question.
enabled=false;rows=[{type:'user',text:'Pending saved question'}];version++;edited=false;
loaded=await history.load('test');const removed=await history.remove([...loaded,{type:'assistant',text:'Private completion',complete:true}],1);
assert.deepEqual(removed,[]);assert.deepEqual(rows,[]);
assert.equal(calls.filter(call=>call.path.endsWith('/messages')).length,2,'Only the explicitly enabled save was admitted');
assert.equal(calls.filter(call=>['/api/jobs','/api/conversations/runs'].includes(call.path)).length,0);
api.disconnect();history.reset();
console.log('History-off removal checks passed: existing archive plus private new turns, persisted-only deletion, unsaved answer pair, no new text stored while disabled, detachment/reopen and later append alignment');

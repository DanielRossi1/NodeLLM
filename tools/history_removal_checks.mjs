import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as history from '../web/chat-history.js';
import {without} from '../web/chat-exchange.js';
globalThis.window={dispatchEvent(){}};
const original=[{type:'user',text:'Discarded'},{type:'assistant',text:'Discarded answer',complete:true},{type:'user',text:'Kept'},{type:'assistant',text:'Kept answer',complete:true,runId:'old-run'}];
let rows=structuredClone(original),version=1,edited=false,fail=false,delay=null;const calls=[];
const json=value=>new Response(JSON.stringify(value));
globalThis.fetch=async(path,options)=>{
  calls.push({path,method:options.method,body:options.body?JSON.parse(options.body):null,key:options.headers.Authorization});
  if(path==='/api/session')return json({userId:'test'});
  if(path==='/api/profile')return json({historyEnabled:true});
  if(path.endsWith('/branches'))return json({branches:[]});
  if(path.includes('/rows/'))return json({messages:rows,version});
  if(path.endsWith('/remove')){
    if(fail)return new Response('{"message":"Conflict"}',{status:409});
    if(delay)return new Promise(resolve=>{delay.resolve=resolve;});
    rows=without(rows,JSON.parse(options.body).index);version++;edited=true;return json({id:'test',version,contextEdited:edited});
  }
  if(path==='/api/chats/test')return json({id:'test',title:'Fixture',paged:true,version,contextEdited:edited});
  throw Error(path);
};
await api.connect('user-one');
let messages=await history.load('test');assert.equal(history.contextEdited(),false);
const deleted=await history.remove(messages,0);assert.deepEqual(deleted,original.slice(2));assert.equal(history.contextEdited(),true);
assert.deepEqual(messages,original,'The UI archive changes only after a successful deletion');
assert.deepEqual((await history.load('test')),original.slice(2));assert.equal(history.contextEdited(),true,'The run detachment survives reopen');
assert.equal(calls.filter(call=>['/api/jobs','/api/conversations/runs'].includes(call.path)).length,0);
fail=true;await assert.rejects(history.remove(deleted,0),/Conflict/);assert.deepEqual(rows,original.slice(2));fail=false;
delay={};const late=history.remove(deleted,0);await new Promise(resolve=>setImmediate(resolve));assert.ok(delay.resolve);
history.reset();await api.connect('user-two');delay.resolve(json({id:'test',version:99,contextEdited:true}));assert.equal(await late,null);
assert.equal(history.contextEdited(),false);assert.equal(history.versions().id,null);
assert.equal(calls.at(-2).key,'Bearer user-one','A dispatched delete retains the original identity');
history.reset();globalThis.fetch=async(path)=>json(path==='/api/profile'?{historyEnabled:false}:{userId:'test'});
assert.deepEqual(await history.remove(original,3),original.slice(0,2));assert.equal(history.contextEdited(),true);
// Turning history on later must persist the detachment even for a newly created archive.
let created=false,enabled=false;rows=[];version=1;
globalThis.fetch=async(path,options)=>{
  const body=options.body?JSON.parse(options.body):null;
  if(path==='/api/profile')return json({historyEnabled:enabled});
  if(path==='/api/chats/archive'){assert.equal(body.contextEdited,true);created=true;return json({id:'new',version,contextEdited:true});}
  if(path.endsWith('/messages')){rows.push(...body.messages);return json({version:++version});}
  if(options.method==='PATCH'){
    const index=Number(path.split('/').at(-1)),old=rows[index];old.text=old.text.slice(0,body.offset)+body.text;
    for(const [key,value]of Object.entries(body.changes))value===null?delete old[key]:old[key]=value;
    return json({version:++version});
  }
  if(path.endsWith('/branches'))return json({branches:[]});
  if(path.includes('/rows/'))return json({messages:rows,version});
  if(path==='/api/chats/new')return json({id:'new',title:'Local after delete',paged:true,version,contextEdited:true});
  if(path==='/api/chats')assert.fail('A detached local chat must persist contextEdited; legacy title/messages storage would lose it.');
  throw Error(path);
};
const local=await history.remove(original,0);assert.equal(created,false);enabled=true;await history.save(local);assert.equal(created,true);
await history.load('new');assert.equal(history.contextEdited(),true);assert.deepEqual(rows,original.slice(2));
api.disconnect();history.reset();
console.log('History removal checks passed: coherent exchange, commit-before-view, 409 preservation, no automatic job/replay, context detachment after reopen, stale identity and history-off local deletion');

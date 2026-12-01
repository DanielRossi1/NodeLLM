import assert from 'node:assert/strict';
import {save,load} from '../web/chat-archive.js';
import {prepare,previousRun} from '../web/chat-context.js';
const rows=[];let version=1;let chunks=0;
const client=async(path,options)=>{
  const body=options?.body?JSON.parse(options.body):null;
  if(path==='/api/chats/archive') return {id:'archive',version};
  if(path.endsWith('/messages')){assert.equal(body.expectedVersion,version);rows.push(...body.messages);return {version:++version};}
  if(options?.method==='PATCH'){
    assert.equal(body.expectedVersion,version);const index=Number(path.split('/').at(-1));
    const row=rows[index];row.text=row.text.slice(0,body.offset)+body.text;
    for(const [key,value]of Object.entries(body.changes))value===null?delete row[key]:row[key]=value;
    assert.ok(Buffer.byteLength(options.body)<65536);chunks++;return {version:++version};
  }
  if(path.includes('/rows/')){const start=Number(path.split('/').at(-1));return {version,messages:rows.slice(start,start+16),next:start+16<rows.length?start+16:undefined};}
  throw Error(path);
};
const state={id:null,title:'Long',client,paged:false,version:0,saved:[]};
const messages=Array.from({length:140},(_,i)=>({type:i%2?'assistant':'user',text:`Message ${i}`,complete:true}));
messages[139].text='🚀'.repeat(12000);
await save(state,messages,()=>true);
assert.deepEqual(rows,messages);assert.ok(chunks>140);
assert.deepEqual(await load(client,{id:'archive',version},()=>true),messages);
const snapshot=JSON.stringify(rows);await save(state,messages,()=>false);assert.equal(JSON.stringify(rows),snapshot);
const bounded=prepare([...messages,{type:'user',text:'Latest'}],{rollingContext:true});
assert.ok(bounded.body.messages.length<=64);assert.equal(bounded.body.messages[0].role,'user');assert.equal(bounded.body.messages.at(-1).content,'Latest');
assert.ok(Buffer.byteLength(JSON.stringify(bounded.body))<=64000);assert.ok(bounded.transportRemovedTurns>0);
assert.throws(()=>prepare([{type:'user',text:'x'.repeat(70000)}],{rollingContext:true}));
const mixed=[{type:'user',text:'Name Iris'},{type:'assistant',text:'Thought</think>Iris',reasoningPrefilled:true,complete:true,runId:'older'},
  {type:'user',text:'Città Roma'},{type:'assistant',text:'<think>Private</think>Roma',complete:true}];
assert.equal(previousRun(mixed),null,'A previous tool run cannot bypass newer plain-chat turns');
assert.equal(previousRun(mixed.slice(0,2)),'older');
assert.equal(previousRun([...mixed,{type:'user',text:'Failed request'}]),null);
const request=prepare([...mixed,{type:'user',text:'Ricorda nome e città'}],{rollingContext:true},{tools:['code.execute']});
assert.deepEqual(request.body.messages.map(message=>message.content),['Name Iris','Iris','Città Roma','Roma','Ricorda nome e città']);
assert.equal(mixed[1].text,'Thought</think>Iris','The archive retains the original reasoning');
console.log('Chat archive checks passed: 140 messages/emoji chunks, optimistic version, paging, stale cancellation, bounded whole-turn transport');

const controls={type:'assistant',text:'\u0000'.repeat(8192),reasoning:'r'.repeat(23000),reasoningTruncated:false,complete:true};
const beforeChunks=chunks;await save(state,[...messages,controls],()=>true);assert.deepEqual(rows.at(-1),controls);assert.ok(chunks-beforeChunks>=2,'large metadata is sent separately from the escaped text');

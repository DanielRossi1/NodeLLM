import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import * as api from '../web/api.js';
import * as chat from '../web/chat.js';
import {JobSession} from '../web/job-session.js';
import {ConversationSession} from '../web/conversation-session.js';
globalThis.crypto ||= webcrypto;
for(const Type of [JobSession,ConversationSession]) {
  let calls=0;const session=new Type(async()=>{calls++;return {id:crypto.randomUUID()};});
  await session.cancel();await assert.rejects(()=>session.submit({prompt:'Never admit'}),/cancelled before admission/i);
  assert.equal(calls,0,'Stop before submission must not create a request just to cancel it');
  assert.equal(session.admissionStarted,undefined);
}
// Hold the real chat's second history save (the correlation record), press Stop, then allow the save.
const controls=Object.fromEntries(['messages','welcome','send','stop-generation','chat-scroll','composer','prompt','history-toggle'].map(id=>[id,{
  value:'',hidden:false,disabled:false,style:{},textContent:'',children:[],setAttribute(){},addEventListener(){},removeEventListener(){}}]));
globalThis.document={querySelector:s=>s==='#messages'?null:s==='#composer [type=submit]'?controls.send:controls[s.slice(1)],querySelectorAll:()=>[]};globalThis.window={dispatchEvent(){}};
const json=value=>new Response(JSON.stringify(value));let stored=[],held,posts=0,gets=0,deletes=0;
globalThis.fetch=async(path,options={})=>{
  if(path==='/api/session')return json({userId:'stop-fixture'});
  if(path==='/api/profile')return json({historyEnabled:true});
  if(options.method==='POST' && ['/api/jobs','/api/conversations/runs'].includes(path)){posts++;return json({id:crypto.randomUUID(),state:'COMPLETED'});}
  if(path.startsWith('/api/admissions/')){gets++;throw Error('No receipt should be read');}
  if(options.method==='DELETE'){deletes++;return json({cancelled:true});}
  if(path==='/api/chats' || path==='/api/chats/saved') {
    if(options.method){stored=JSON.parse(options.body).messages;if(stored.at(-1).admissionId)return new Promise(resolve=>{held=()=>resolve(json({id:'saved'}));});return json({id:'saved'});}
    return json({id:'saved',title:'Stop',messages:stored});
  }
  if(path.endsWith('/branches'))return json({branches:[]});
  throw Error('Unexpected '+path);
};
await api.connect('stop-key');chat.bind(()=>{});controls.prompt.value='Stop this while saving';
const sending=controls.composer.onsubmit({preventDefault(){}});
for(let n=0;n<30&&!held;n++)await new Promise(resolve=>setImmediate(resolve));assert.equal(typeof held,'function');
await controls['stop-generation'].onclick();held();await sending;
assert.equal(posts,0);assert.equal(gets,0);assert.equal(deletes,0);assert.equal(chat.busy(),false);
// The final history save now runs in the background (busy clears first): wait for it, bounded, before reading what was stored.
for(let n=0;n<30&&!/cancelled before admission/i.test(stored.at(-1)?.text||'');n++)await new Promise(resolve=>setImmediate(resolve));
assert.match(stored.at(-1).text,/cancelled before admission/i);assert.equal(stored.at(-1).admissionId,undefined);
await chat.open('saved');for(let n=0;n<30&&chat.busy();n++)await new Promise(resolve=>setImmediate(resolve));
assert.equal(posts+gets+deletes,0,'Reopening a pre-admission cancellation cannot create or recover a request');
await chat.reset();api.disconnect();
console.log('Pre-admission Stop passed: both session types, paused history write, zero POST/GET/DELETE, no operational ID and inert reopen');

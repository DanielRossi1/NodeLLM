import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import * as api from '../web/api.js';
import * as chat from '../web/chat.js';
globalThis.crypto ||= webcrypto;
const controls=Object.fromEntries(['messages','welcome','send','stop-generation','chat-scroll','composer','prompt','history-toggle'].map(id=>[id,{
  value:'',hidden:false,disabled:false,style:{},textContent:'',children:[],setAttribute(){},addEventListener(){},removeEventListener(){}}]));
globalThis.document={querySelector:s=>s==='#messages'?null:s==='#composer [type=submit]'?controls.send:controls[s.slice(1)],querySelectorAll:()=>[]};
globalThis.window={dispatchEvent(){}};
const json=(value,status=200)=>new Response(JSON.stringify(value),{status});
let stored=[],calls=[],mode='offline',token,posts=0,history=true,saveFails=false;const job=crypto.randomUUID();
globalThis.fetch=async(path,options)=>{
  calls.push([path,options.method||'GET']);
  if(path==='/api/session')return json({userId:'fixture'});
  if(path==='/api/profile')return json({historyEnabled:history});
  if(path==='/api/chats' || path==='/api/chats/saved'){
    if(options.method){if(saveFails)return json({code:'NO_SPACE',message:'Storage unavailable'},503);stored=JSON.parse(options.body).messages;return json({id:'saved'});}
    return json({id:'saved',title:'Fixture',messages:stored});
  }
  if(path==='/api/chats/saved/branches')return json({branches:[]});
  if(path==='/api/jobs' && options.method==='POST') {
    posts++;const data=JSON.parse(options.body);token=data.requestId;
    if(history)assert.equal(stored.at(-1).admissionId,token,'Save correlation before the only POST');
    assert.equal(data.messages.at(-1).content,'Question');assert.ok(!data.messages.some(m=>m.content==='Waiting for admission…'));
    throw Error('Response lost');
  }
  if(path.startsWith('/api/admissions/')){
    assert.equal(path,`/api/admissions/${token}`);
    if(mode==='offline')throw Error('Offline');
    if(mode==='missing')return json({message:'Unknown',code:'ADMISSION_NOT_FOUND'},404);
    if(mode==='pending')return json({state:'PENDING',endpoint:'/api/jobs'},202);
    return json({state:'ADMITTED',endpoint:'/api/jobs',id:job});
  }
  if(path===`/api/jobs/${job}`)return json({state:'COMPLETED',output:'42',outcome:{reason:'STOP'}});
  throw Error('Unexpected '+path);
};
// The final history save runs in the background after busy clears: give it bounded ticks to land before reading storage.
async function done(){for(let n=0;n<100&&chat.busy();n++)await new Promise(r=>setImmediate(r));assert.equal(chat.busy(),false);for(let n=0;n<30;n++)await new Promise(r=>setImmediate(r));}
await api.connect('captured');chat.bind(()=>{});controls.prompt.value='Question';await controls.composer.onsubmit({preventDefault(){}});await done();
assert.equal(posts,1);assert.equal(stored.at(-1).type,'error');assert.equal(stored.at(-1).admissionId,token);
for(mode of ['missing','pending','offline']) {
  await chat.open('saved');await done();assert.equal(stored.at(-1).admissionId,token);assert.equal(posts,1);
}
mode='found';await chat.open('saved');await done();
assert.equal(stored.at(-1).text,'42');assert.equal(stored.at(-1).jobId,job);assert.equal(stored.at(-1).admissionId,undefined);assert.equal(posts,1);
assert.equal(calls.filter(c=>c[0]==='/api/jobs' && c[1]==='POST').length,1,'Reload/reopen never resends');
await chat.reset();stored=[];saveFails=true;const before=posts;controls.prompt.value='Question';await controls.composer.onsubmit({preventDefault(){}});
assert.equal(posts,before,'Failed pre-admission history save must not dispatch');
saveFails=false;history=false;await chat.reset();stored=[];mode='found';controls.prompt.value='Question';await controls.composer.onsubmit({preventDefault(){}});
assert.deepEqual(stored,[],'History-off must not save correlation, prompt or answer');assert.equal(posts,before+1);
await chat.reset();api.disconnect();
console.log('Chat admission passed: durable correlation before POST, lost response/reopen with one admission, 404/pending/offline retained, storage failure blocks dispatch, history-off stays off');

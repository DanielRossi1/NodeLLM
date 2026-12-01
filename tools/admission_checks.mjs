import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import * as admission from '../web/admission.js';
import {JobSession} from '../web/job-session.js';
import {ConversationSession} from '../web/conversation-session.js';
import * as recovery from '../web/chat-recovery.js';
globalThis.crypto ||= webcrypto;
const id=crypto.randomUUID();
for(const [Type,endpoint,kind] of [[JobSession,'/api/jobs','job'],[ConversationSession,'/api/conversations/runs','conversation']]) {
  const calls=[],session=new Type(async(path,options={})=>{
    calls.push([path,options]);
    if(options.method==='POST')throw Error('Reply lost');
    if(path.startsWith('/api/admissions/'))return {state:'ADMITTED',endpoint,id};
    return {state:'COMPLETED',output:'42'};
  });
  const answer={type:'assistant',text:'Waiting',complete:false};admission.prepare(session,answer,kind);
  const token=answer.admissionId;assert.match(token,/^[a-f0-9-]{36}$/);
  await session.submit({prompt:'Fixture'});admission.attach(session,answer,kind);
  assert.equal(session.id,id);assert.equal(session.requestId,token);assert.equal(session.restored,true);
  assert.equal(calls.length,2);assert.equal(calls[0][0],endpoint);assert.equal(JSON.parse(calls[0][1].body).requestId,token);
  assert.equal(calls[1][0],`/api/admissions/${token}`);assert.equal(calls[1][1].method,undefined);
  assert.equal(answer.admissionId,undefined);assert.equal(answer[kind==='job'?'jobId':'runId'],id);
  assert.equal((await session.read()).state,'COMPLETED');
  assert.equal(calls.filter(c=>c[1].method==='POST').length,1);
}
for(const mode of ['pending','missing','unknown']) {
  const calls=[],session=new JobSession(async(path,options={})=>{
    calls.push([path,options.method||'GET']);
    if(options.method==='POST')throw Error('Timeout');
    if(mode==='missing')throw Object.assign(Error('Missing'),{status:404});
    return {state:mode==='pending'?'PENDING':'UNKNOWN',endpoint:'/api/jobs'};
  });
  const answer={type:'assistant',complete:false,text:'Waiting'};admission.prepare(session,answer,'job');
  try {await session.submit({prompt:'Fixture'});assert.fail('Unconfirmed admission accepted');}
  catch(error){admission.failed(session,answer,error);}
  assert.equal(answer.type,'error');assert.ok(answer.admissionId);assert.equal(recovery.pending([answer]),answer);
  assert.equal(recovery.normalize(answer),answer);assert.equal(calls.filter(c=>c[1]==='POST').length,1);
  await session.cancel();assert.equal(calls.length,2,'No unbound cancellation or repeat submission');
}
const rejected=new JobSession(async()=>{throw Object.assign(Error('Invalid request'),{status:400});});
const rejectedAnswer={type:'assistant',complete:false};admission.prepare(rejected,rejectedAnswer,'job');
try{await rejected.submit({});assert.fail();}catch(error){admission.failed(rejected,rejectedAnswer,error);}
assert.equal(rejectedAnswer.admissionId,undefined);assert.equal(rejectedAnswer.text,'Invalid request');
let saved=0;const stale=new JobSession(async()=>({state:'ADMITTED',endpoint:'/api/jobs',id}));
const staleAnswer={type:'error',text:'Unconfirmed',complete:false};admission.prepare(stale,staleAnswer,'job');
assert.equal(await admission.resume(stale,staleAnswer,'job',()=>false,async()=>saved++),false);
assert.equal(saved,0);assert.equal(staleAnswer.type,'error','A stale receipt must not overwrite another chat');
console.log('Admission sessions passed: one POST, GET-only recovery, uncertain/pending retention, typed rejection, scoped deferred cancellation and stale navigation');

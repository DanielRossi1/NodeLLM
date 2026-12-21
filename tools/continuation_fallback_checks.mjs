import assert from 'node:assert/strict';
import {submitContinuation} from '../web/chat-context.js';
// Node 18 needs the Web Crypto global that the browser provides; a counter keeps request IDs distinct in the check.
if(!globalThis.crypto?.randomUUID){let n=0;globalThis.crypto={randomUUID:()=>`request-${++n}`};}
const messages=[{type:'user',text:'Earlier question'},{type:'assistant',text:'<think>private</think>Earlier answer',complete:true,finishReason:'STOP'},
  {type:'user',text:'Again?'},{type:'assistant',text:'',complete:false}];
const continuation={body:{previousRun:'11111111-1111-4111-8111-111111111111',messages:[{role:'user',content:'Again?'}],parameters:{},tools:['code.run']}};
const expired=Object.assign(new Error('Continuation expired'),{status:409,code:'CONTINUATION_EXPIRED'});

// Expired journal: one retry with the full prepared history, a fresh request ID and the answer correlation updated.
const sent=[];
const session={requestId:'first-request',admissionStarted:true,async submit(body){sent.push({body,requestId:this.requestId});if(body.previousRun)throw expired;}};
const answer={type:'assistant',admissionId:'first-request'};
const used=await submitContinuation(session,answer,continuation,messages,{},['code.run']);
assert.equal(sent.length,2);
assert.equal(sent[1].body.previousRun,undefined);
assert.deepEqual(sent[1].body.messages.map(message=>message.content),['Earlier question','Earlier answer','Again?']);
assert.deepEqual(sent[1].body.tools,['code.run']);
assert.notEqual(sent[1].requestId,'first-request');
assert.equal(answer.admissionId,session.requestId);
assert.equal(used.body,sent[1].body);

// A previous run that cannot be continued (400) also falls back to the full history, once.
const unfinished=Object.assign(new Error('Wait for the conversation to finish'),{status:400});
const sentUnfinished=[];
await submitContinuation({requestId:'a',async submit(body){sentUnfinished.push(body);if(body.previousRun)throw unfinished;}},{},continuation,messages,{},['code.run']);
assert.equal(sentUnfinished.length,2);assert.equal(sentUnfinished[1].previousRun,undefined);
await assert.rejects(submitContinuation({submit:async()=>{throw Object.assign(new Error('Bad tools'),{status:400})}},{},continuation,messages,{},[]),{status:400});

// Other failures, and full histories that fail with the same code, are never retried.
const busy=Object.assign(new Error('Busy'),{status:429,code:'CONVERSATION_QUEUE_FULL'});
await assert.rejects(submitContinuation({submit:async()=>{throw busy}},{},continuation,messages,{},[]),{code:'CONVERSATION_QUEUE_FULL'});
let calls=0;
await assert.rejects(submitContinuation({submit:async()=>{calls++;throw expired}},{},{body:{messages:[]}},messages,{},[]),{code:'CONTINUATION_EXPIRED'});
assert.equal(calls,1);
// Success on the first try never touches the fallback.
const once=[];await submitContinuation({submit:async body=>once.push(body)},{},continuation,messages,{},[]);assert.equal(once.length,1);
console.log('Continuation fallback checks passed: one retry on CONTINUATION_EXPIRED with the full history and a new request ID');

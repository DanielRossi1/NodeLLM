import assert from 'node:assert/strict';
const id='12345678-1234-1234-1234-123456789abc';
globalThis.location={origin:'https://nodellm.local'};
const messages=[];
const port={postMessage(raw){
  const message=JSON.parse(raw);messages.push(message);
  queueMicrotask(()=>{
    if(message.kind==='watch') {
      port.onmessage({data:JSON.stringify({id:message.id,kind:'delta',state:'RUNNING',text:'Partial 🚀 plus'})});
      port.onmessage({data:JSON.stringify({id:message.id,kind:'delta',state:'COMPLETED',text:' final'})});
      port.onmessage({data:JSON.stringify({id:message.id,kind:'end',state:'COMPLETED'})});
    }else port.onmessage({data:JSON.stringify({id:message.id,kind:'reply',status:404,body:'{"message":"Missing","code":"JOB_NOT_FOUND"}'})});
  });
}};
globalThis.__nodellmPortInbox={listen:handler=>handler(port)};
const {JobSession}=await import('../web/job-session.js');
let reads=0;const updates=[],calls=[];
const session=new JobSession(async(path,options={})=>{calls.push([path,options.method||'GET']);reads++;return {state:reads===1?'RUNNING':'COMPLETED',output:reads===1?'Partial 🚀':'Partial 🚀 plus final'};},id);
const result=await session.follow(value=>updates.push(value.output));
assert.deepEqual(updates,['Partial 🚀','Partial 🚀 plus','Partial 🚀 plus final']);
assert.equal(result.output,'Partial 🚀 plus final');assert.equal(messages.filter(message=>message.kind==='watch').length,1);
assert.equal(calls.every(([path,method])=>path===`/api/jobs/${id}`&&method==='GET'),true);
const completed=new JobSession(async()=>({state:'COMPLETED',output:'Final'}),id);
await completed.follow(()=>{});assert.equal(messages.length,1,'A terminal restored job never opens a native watch');
const inactive=new JobSession(async()=>({state:'RUNNING',output:'Partial'}),id);
assert.equal(await inactive.follow(()=>{throw Error('Stale update');},()=>false),null);assert.equal(messages.length,1);
const {request,RequestError}=await import('../web/api.js');
await assert.rejects(()=>request(`/api/jobs/${id}`),error=>error instanceof RequestError&&error.status===404&&error.code==='JOB_NOT_FOUND');
console.log('Native job recovery checks passed: server prefix replaces saved text, no duplicate Unicode, final read, no terminal/stale watch, typed native errors');

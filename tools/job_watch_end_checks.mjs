// Real source modules in independent VM contexts; fake native port, job reads and poll clock. No browser/network/device.
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
const root=new URL('../web/',import.meta.url).pathname;
const id='12345678-1234-1234-1234-123456789abc';
async function scenario(c) {
  let clock=0,live=true,reads=0,delivered=false,timers=0;
  const sent=[],calls=[],updates=[];
  const port={postMessage(raw) {
    const m=JSON.parse(raw);sent.push(m);
    if(m.kind!=='watch')throw Error('Unexpected native message');
    queueMicrotask(()=>{
      if(c.leave==='watch')live=false;
      port.onmessage({data:JSON.stringify({id:m.id,kind:'delta',state:'RUNNING',text:'Saved 🚀 prefix'})});
      port.onmessage({data:JSON.stringify({id:m.id,kind:'end',state:c.early?null:c.terminal,error:c.error||null})});
    });
  }};
  const context=vm.createContext({console,window:{addEventListener(){},removeEventListener(){}},document:{addEventListener(){},removeEventListener(){}},location:{origin:c.web?'https://external.invalid':'https://nodellm.local'},
    __nodellmPortInbox:{listen:fn=>fn(port)},queueMicrotask,
    setTimeout(fn,ms){const token=++timers;if(ms===400)queueMicrotask(()=>{clock+=ms;fn();});return token;},clearTimeout(){}});
  const cache=new Map();
  async function module(file) {
    if(cache.has(file))return cache.get(file);
    const unused={'tool-history.js':"export const append=()=>{throw Error('Wrong tool path');};export const status=()=>{throw Error('Wrong tool path');};",'message-reasoning.js':"export const snapshot=()=>{throw Error('Wrong reasoning path');};"};
    const value=new vm.SourceTextModule(unused[path.basename(file)]||readFileSync(file,'utf8'),{context,identifier:file});cache.set(file,value);
    await value.link(spec=>module(path.resolve(path.dirname(file),spec)));return value;
  }
  const entry=await module(path.join(root,'job-session.js'));await entry.evaluate();
  const session=new entry.namespace.JobSession(async(url,options={})=>{
    reads++;calls.push({url,method:options.method||'GET',at:clock});
    if(c.readError)throw Object.assign(Error('Offline'),{status:503});
    if(c.leave==='read'&&delivered)live=false;
    const initial=c.restored&&reads===1;
    const final=c.initialTerminal||(!initial&&(!c.early||reads>=(c.restored?4:3)));
    return {state:final?c.terminal:'RUNNING',output:final?'Saved 🚀 prefix final':c.empty?'':'Saved 🚀 prefix'};
  },id);
  session.restored=!!c.restored;
  if(c.leave==='initial')live=false;
  let result,error,answer;
  try {
    if(c.chatFlow){
      const chat=await module(path.join(root,'chat-follow.js'));await chat.evaluate();
      answer={type:'assistant',jobId:id,complete:false,text:''};const messages=[answer];
      await chat.namespace.follow(session,answer,{messages,toolRun:false,active:()=>live,persist:async()=>{},paint:()=>{}});
      result={state:answer.jobState,output:answer.text};
    }else result=await session.follow(value=>{updates.push({state:value.state,output:value.output});delivered=true;},()=>live);
  }
  catch(e){error={message:e.message,status:e.status};}
  const assertions={
    terminal:c.readError?error?.status===503:c.leave?result===null:result?.state===c.terminal,
    sameIdReadOnly:calls.every(call=>call.url===`/api/jobs/${id}`&&call.method==='GET'),
    oneWatch:sent.filter(m=>m.kind==='watch').length<2,
    noNativeWeb:c.web?sent.length===0:true,
    noDuplicateUnicode:updates.every(item=>!item.output?.includes('prefixSaved')),
  };
  if(c.initialTerminal)assertions.noWatch=sent.length===0;
  if(c.chatFlow){assertions.answerComplete=answer.complete===true;assertions.notError=answer.type==='assistant';}
  return {name:c.name,passed:Object.values(assertions).every(Boolean),assertions,result:result?{state:result.state,output:result.output}:null,
    error,answer,reads,watches:sent.length,pollReadTimes:calls.map(call=>call.at)};
}
const cases=[];
for(const terminal of ['COMPLETED','FAILED','CANCELLED','INTERRUPTED'])for(const restored of [false,true]) {
  for(const error of ['Update interrupted.','Request unavailable.','Too many active updates: try again shortly.'])
    cases.push({name:`early/${terminal}/${restored}/${error}`,terminal,restored,early:true,error});
  cases.push({name:`normal/${terminal}/${restored}`,terminal,restored});
}
for(const terminal of ['COMPLETED','FAILED','CANCELLED','INTERRUPTED']) {
  cases.push({name:`web/${terminal}`,terminal,early:true,web:true});
  cases.push({name:`restored-terminal/${terminal}`,terminal,restored:true,initialTerminal:true});
}
for(const leave of ['initial','watch','read'])cases.push({name:'inactive/'+leave,terminal:'COMPLETED',restored:leave==='initial',leave});
cases.push({name:'read-failure',terminal:'FAILED',readError:true});
for(const restored of [false,true])for(const empty of [false,true])cases.push({name:`chat-flow/${restored}/${empty}`,chatFlow:true,empty,restored,early:true,terminal:'COMPLETED'});
const rows=[];for(const c of cases)rows.push(await scenario(c));
const failed=rows.filter(row=>!row.passed);
console.log(JSON.stringify({cases:rows.length,passed:rows.length-failed.length,failed:failed.length}));
if(failed.length){console.error(JSON.stringify(failed,null,2));process.exitCode=1;}

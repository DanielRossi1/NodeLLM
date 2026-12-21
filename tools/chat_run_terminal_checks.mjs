// Terminal-run regression: a cancelled or missing (404) run must not stay a pending runId that every
// reopen follows again. Jobs already become inert through jobState; runs have no state field.
import assert from 'node:assert/strict';
import {abandon,failure,pending,finish,reconnectable,render} from '../web/chat-recovery.js';
import {previousRun} from '../web/chat-context.js';
const id='12345678-1234-1234-1234-123456789abc',gone=Object.assign(new Error('Conversation unavailable'),{status:404});
const partial=()=>({type:'assistant',text:'Half an answer',runId:id,complete:false,outputStarted:true,createdAt:5,
  reasoning:['plan'],reasoningTruncated:false,contextWindow:{contextSize:4096},toolReasoningPrefilled:true});
// Reopen path: a 404 on a run makes it inert IN PLACE: every field kept, only the type changes; a notice is added once.
let messages=[{type:'user',text:'Q'},partial()];const before={...messages[1]};failure(messages,messages[1],gone,()=>7);
assert.deepEqual(messages[1],{...before,type:'error'},'nothing lost: text, reasoning, contextWindow, runId and flags stay');
assert.equal(messages.filter(message=>/Response interrupted/.test(message.text)).length,1);
assert.equal(pending(messages),undefined);assert.equal(previousRun(messages),null);
// No output yet: the same notice as a missing job.
messages=[{type:'user',text:'Q'},{type:'assistant',text:'Running tools…',runId:id,complete:false,outputStarted:false}];abandon(messages,messages[1]);
assert.equal(messages[1].type,'error');assert.match(messages[1].text,/no longer available/);
// Transport errors keep the run pending (reconnect on reopen), as today.
messages=[{type:'user',text:'Q'},partial()];failure(messages,messages[1],new TypeError('Failed to fetch'));
assert.equal(pending(messages),messages[1]);
// Only live, incomplete run messages change: jobs, completed runs and unknown messages are left alone.
for(const message of [{type:'assistant',text:'Done',runId:id,complete:true},{type:'assistant',text:'x',jobId:id,jobState:'CANCELLED',complete:false},{type:'error',text:'e'}]){
  const list=[message],copy={...message};abandon(list,message);assert.deepEqual(list[0],copy);
}
abandon([],partial());
for(const state of ['COMPLETED','FAILED','CANCELLED','INTERRUPTED'])for(const output of ['','Half an answer']){
  const answer={...partial(),text:output,outputStarted:!!output},before=structuredClone(answer),list=[{type:'user',text:'Q'},answer];
  finish(list,answer,{state,output,error:state==='FAILED'?'Known failure':null});
  if(state==='CANCELLED'&&!output){assert.deepEqual(list,[{type:'user',text:'Q'}],'an empty cancel leaves no row and no notice');continue;}
  for(const key of ['reasoning','reasoningTruncated','contextWindow','runId','createdAt','toolReasoningPrefilled']){
    assert.deepEqual(answer[key],before[key],`${state}: retain ${key}`);
  }
  assert.equal(answer.complete,state==='COMPLETED'||(state==='CANCELLED'&&!!output));
  assert.equal(pending(list),undefined);
  if(output)assert.equal(answer.text,output);
  if(state==='CANCELLED'){assert.equal(answer.type,'assistant');assert.equal(answer.finishReason,'CANCELLED');assert.equal(previousRun(list),id);}
  else if(state!=='COMPLETED')assert.equal(previousRun(list),null);
}
// A cancel with a node reason and no text keeps the reason; the old misleading "before any text" wording is gone.
{const answer=partial(),list=[answer];answer.text='';answer.outputStarted=false;finish(list,answer,{state:'CANCELLED',output:'',error:'Conversation time limit exceeded.'});
 assert.equal(answer.text,'Conversation time limit exceeded.');}
// The "Stopped" marker: small, only under an assistant answer stopped part-way; failed/interrupted keep their note; completed shows none.
globalThis.document={createElement:()=>({className:'',textContent:''})};
const marks=message=>{const rows=[];render({append:row=>rows.push(row)},message);return rows;};
assert.deepEqual(marks({type:'assistant',text:'Half',complete:true,finishReason:'CANCELLED'}).map(row=>row.textContent),['Stopped']);
assert.match(marks({type:'assistant',text:'Half',complete:false,jobId:id,jobState:'CANCELLED'})[0].className,/small/);
assert.equal(marks({type:'assistant',text:'Done',complete:true,finishReason:'STOP'}).length,0);
assert.match(marks({type:'assistant',text:'x',jobState:'FAILED'})[0].textContent,/Response failed/);
assert.equal(marks({type:'error',text:'e',finishReason:'CANCELLED'}).length,0);
const attached={id},answer=partial();
assert.equal(reconnectable(attached,answer,new TypeError('Offline'),true),true);
assert.equal(reconnectable(attached,answer,Object.assign(Error('Unavailable'),{status:503}),true),true);
assert.equal(reconnectable(attached,answer,gone,true),false);
assert.equal(reconnectable(attached,answer,new Error('Offline'),false),false);
assert.equal(reconnectable({},answer,new Error('Offline'),true),false);
assert.equal(reconnectable(attached,{...answer,admissionId:id},new Error('Unknown admission'),true),false);
console.log('Chat run terminal checks passed: cancelled or missing runs become inert text, transport errors still reconnect');

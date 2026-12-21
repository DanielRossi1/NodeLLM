// Select whole recent turns for the bounded transport; the server then fits exact tokenizer tokens.
import {splitReasoning} from './message-reasoning-split.js';
import {includeInContext,parsingState} from './chat-recovery.js';
import {sendable} from './image-capability.js';
export function previousRun(messages) {
  const latest=messages.filter(message=>['user','assistant'].includes(message.type)).at(-1);
  return latest?.type==='assistant' && latest.complete && latest.runId ? latest.runId : null;
}
export function prepare(messages,parameters,extra={}) {
  const history=messages.filter(message=>['user','assistant'].includes(message.type) && includeInContext(message))
    .map(message=>{const state=parsingState(message),files=message.type==='user'?sendable(message.attachments||[]):[];return {role:message.type,content:message.type==='assistant'
      ? splitReasoning(message.text,!!message.reasoningPrefilled,state.complete,state.finishReason).answer : message.text,
      ...(files.length?{attachments:files.map(file=>file.id)}:{})};})
    .filter(message=>message.content.trim());
  let dropped=0;
  const body=()=>({messages:history.slice(dropped),parameters,...extra});
  const fits=()=>history.length-dropped<=64 && history.slice(dropped).reduce((total,message)=>total+(message.attachments?.length||0),0)<=8 && history.slice(dropped).reduce((total,message)=>total+message.content.length,0)<=32000 &&
    new TextEncoder().encode(JSON.stringify(body())).length<=64000;
  while(!fits()) {
    const next=history.findIndex((message,index)=>index>dropped && message.role==='user');
    if(next<0) throw new Error('The last message is too large. Shorten it before sending.');
    dropped=next;
  }
  return {body:body(),transportRemovedMessages:dropped,transportRemovedTurns:history.slice(0,dropped).filter(message=>message.role==='user').length};
}
/** The previous run cannot continue the chat: its journal was evicted (409), or it is not in a state to continue from (400 'Wait for the conversation to finish'). */
const unusablePrevious=error=>error?.code==='CONTINUATION_EXPIRED' || error?.status===400 && /Wait for the conversation to finish/.test(error.message||'');
// An evicted run journal answers 409 CONTINUATION_EXPIRED: resend once with the full prepared history under a new request ID.
export async function submitContinuation(session,answer,prepared,messages,parameters,tools) {
  try { await session.submit(prepared.body); return prepared; }
  catch(error) {
    if(!unusablePrevious(error) || prepared.body.previousRun===undefined) throw error;
    const full=prepare(messages,parameters,{tools});
    session.requestId=crypto.randomUUID(); session.admissionStarted=false; answer.admissionId=session.requestId;
    await session.submit(full.body);
    return full;
  }
}

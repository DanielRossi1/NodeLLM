// Display metadata can identify a request, but never admits a new one or grants ownership.
import {isTerminal} from './request-state.js';
import {INTERRUPTED_TEXT} from './image-run.js';
export function parsingState(message){return {complete:message.complete!==false||isTerminal(message.jobState),finishReason:isTerminal(message.jobState)&&message.jobState!=='COMPLETED'?'CANCELLED':message.finishReason};}
export const includeInContext=message=>message.complete!==false || message.type==='assistant'&&message.jobId&&isTerminal(message.jobState)&&message.outputStarted===true;
export function pending(messages) {
  return messages.findLast(message=>!message.imageJob && (message.admissionId && message.complete===false || message.type==='assistant' && message.complete===false &&
    (message.runId || message.jobId && !isTerminal(message.jobState))));
}
export function normalize(message) {
  if(message.imageJob && message.complete===false && !message.jobId)return {type:'error',text:INTERRUPTED_TEXT,imageNote:true,...(message.createdAt?{createdAt:message.createdAt}:{})};
  if(message.complete!==false || message.runId || message.jobId || message.admissionId || message.type==='error')return message;
  return {type:'error',text:`Save or response interrupted: ${message.text||'start a new request.'}`,...(message.createdAt?{createdAt:message.createdAt}:{})};
}
/** Keep an admitted request running only when reopening can reach it: attached to the message, a saved chat holds it,
 *  and the error is not a definitive client error (a 4xx such as a missing job or run). Otherwise cancel as before. */
export const reconnectable=(session,answer,error,stored)=>stored && !!session?.id && !answer?.admissionId && !!(answer?.jobId||answer?.runId) &&
  !(error?.status>=400 && error.status<500);
export function failure(messages,answer,error,now=Date.now) {
  if(answer.admissionId) {
    answer.type='error';answer.text='Admission could not be confirmed. Reopen the chat to check; this message will not be sent again.';
    if(error.admissionRejected){answer.text=error.message;delete answer.admissionId;delete answer.admissionKind;}
    return;
  }
  if(answer.runId && error.status===404){abandon(messages,answer);return;}
  if(answer.jobId && error.status===404) {
    answer.jobState='INTERRUPTED';answer.complete=false;
    if(answer.outputStarted===false){answer.type='error';answer.text='This request is no longer available. Send a new request to continue.';}
    return;
  }
  const text=`Could not reconnect: ${error.message}. Reopen the chat to retry; the message will not be sent again.`;
  note(messages,text,now);
}
/** A run cancelled or gone (404) is terminal. Runs have no state field, so it becomes inert in place exactly as a failed run
 *  does in finish(): type 'error', every field kept (reasoning, contextWindow, runId); never pending, never a previousRun. */
export function abandon(messages,answer,now=Date.now){
  if(!messages.includes(answer) || !answer.runId || answer.type!=='assistant' || answer.complete!==false)return;
  answer.type='error';
  if(!answer.outputStarted || !answer.text?.trim())answer.text='This request is no longer available. Send a new request to continue.';
  else note(messages,'Response interrupted. The partial text is kept; the request is not sent again.',now);
}
function note(messages,text,now=Date.now){if(!messages.some(message=>message.type==='error' && message.text===text))messages.push({type:'error',text,createdAt:now()});}
/** Final outcome of a run: an answer without text becomes the error itself, so the error is shown once. */
export function finish(messages,answer,result,now=Date.now){
  answer.complete=result.state==='COMPLETED';
  // Known failed tool runs keep inert text, never a live assistant waiting to reconnect on every reopen.
  if(answer.runId && isTerminal(result.state) && result.state!=='COMPLETED'){
    if(result.state==='FAILED')answer.type='error';else abandon(messages,answer,now);
  }
  if(!result.output){answer.type='error';answer.text=result.error||(result.state==='CANCELLED'?'Response cancelled before any text was written.':'The response ended without text.');}
  else if(result.error)note(messages,result.error,now);
  // The answer is final, but the server could not save it: the owner is told instead of seeing a hung run.
  if(result.persistenceError)note(messages,result.persistenceError,now);
}
export function render(root,message) {
  const labels={CANCELLED:'Response cancelled',FAILED:'Response failed',INTERRUPTED:'Response interrupted'};
  const label=labels[message.jobState];if(!label || message.type!=='assistant')return;
  const note=document.createElement('p');note.className='notice small';
  note.textContent=`${label}. Partial text is kept; the request is not sent again.`;root.append(note);
}

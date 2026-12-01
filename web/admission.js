/** A correlation token is never permission to admit, resend or run a tool. */
export function prepare(session,answer,kind) {
  session.requestId ||= crypto.randomUUID();
  Object.assign(answer,{admissionId:session.requestId,admissionKind:kind});
}
export function attach(session,answer,kind) {
  answer.type='assistant';
  if(kind==='conversation')answer.runId=session.id;
  else Object.assign(answer,{jobId:session.id,jobState:'QUEUED'});
  // The node decides whether the template opened a reasoning block for this turn; capabilities alone are only a fallback.
  if(typeof session.reasoningPrefilled==='boolean') {
    if(kind==='conversation')answer.toolReasoningPrefilled=session.reasoningPrefilled;else answer.reasoningPrefilled=session.reasoningPrefilled;
  }
  delete answer.admissionId;delete answer.admissionKind;
}
export async function resolve(session,endpoint) {
  const receipt=await session.client(`/api/admissions/${session.requestId}`);
  if(receipt.endpoint!==endpoint)throw Error('Admission receipt does not match this request.');
  if(receipt.state==='REJECTED') {
    const {status,error}=receipt.rejection;
    throw Object.assign(Error(error.message),{status,code:error.code,admissionRejected:true});
  }
  if(receipt.state!=='ADMITTED' || !receipt.id)throw Error('Admission is not confirmed yet. Reopen the chat to check; it will not be sent again.');
  session.id=receipt.id;session.restored=true;
  return {id:receipt.id};
}
export async function submit(session,endpoint,body) {
  if(session.cancelRequested)throw Object.assign(Error('Request cancelled before admission.'),{admissionRejected:true});
  session.requestId ||= crypto.randomUUID();session.admissionStarted=true;
  try { return await session.client(endpoint,{method:'POST',body:JSON.stringify({...body,requestId:session.requestId})}); }
  catch(error) {
    // A received validation rejection is conclusive. Network/server failures may hide an admission.
    if(error.status && error.status<500 && error.code!=='ADMISSION_USED')throw Object.assign(error,{admissionRejected:true});
    return resolve(session,endpoint); // GET only, exactly once. Never repeat the POST.
  }
}
export function failed(session,answer,error) {
  if(!answer?.admissionId)return;
  answer.type='error';answer.text=error.admissionRejected || !session.admissionStarted ? error.message
    : 'Admission could not be confirmed. Reopen the chat to check; this message will not be sent again.';
  if(error.admissionRejected || !session.admissionStarted){delete answer.admissionId;delete answer.admissionKind;}
}

export async function resume(session,answer,kind,active,persist) {
  if(!answer.admissionId)return true;
  await resolve(session,kind==='conversation'?'/api/conversations/runs':'/api/jobs');
  if(!active())return false;
  attach(session,answer,kind);await persist();return active();
}

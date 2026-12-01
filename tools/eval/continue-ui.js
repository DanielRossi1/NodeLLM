// Temporary client's own archive fixture; only the explicit button may admit a new run.
window.__continueSmoke=async()=>{
 const api=await import('/api.js'),chat=await import('/chat.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const wait=async fn=>{const end=performance.now()+45000;while(!await fn()){if(performance.now()>end)throw Error('Continue UI timeout');await new Promise(r=>setTimeout(r,100));}};
 if(chat.busy()||document.querySelector('#prompt').value.trim())throw Error('Leave user generation/draft untouched');
 const profile=await call('/api/profile');let id;
 try{
  await call('/api/profile','PATCH',{historyEnabled:true});await chat.reset();
  let header=await call('/api/chats/archive','POST',{title:'Continuation UI fixture'});id=header.id;
  header=await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages:[
   {type:'user',text:'Give a short greeting in Italian.'},
   {type:'assistant',text:'<think>Unfinished fixture reasoning.',finishReason:'LENGTH',complete:true,outputStarted:true}]});
  const before=(await call('/api/jobs')).jobs.length;
  await chat.open(id);await wait(()=>!!document.querySelector('[data-continue]'));
  if((await call('/api/jobs')).jobs.length!==before)throw Error('Opening must not submit');
  document.querySelector('[data-continue]').click();await wait(()=>!chat.busy()&&document.querySelectorAll('.message.assistant').length===2);
  const after=(await call('/api/jobs')).jobs;
  if(after.length!==before+1)throw Error('Continue must admit exactly one job');
  const response=document.querySelector('.message.assistant:last-child');
  if(!response?.querySelector('.answer')?.textContent.trim())throw Error('Continuation returned no final text');
  const saved=await call(`/api/chats/${id}/rows/0`);
  if(saved.messages.length!==4||saved.messages[0].text!=='Give a short greeting in Italian.')throw Error('Original exchange changed');
  return {passed:true,explicitButton:true,noAutomaticSubmission:true,singleNewJob:true,realModelResponse:true,originalExchangePreserved:true};
 }finally{
  await chat.reset();if(id)await call(`/api/chats/${id}`,'DELETE');
  await call('/api/profile','PATCH',{historyEnabled:profile.historyEnabled});
 }
};

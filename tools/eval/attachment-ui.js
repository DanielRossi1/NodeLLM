globalThis.__attachmentUiSmoke=async()=>{
  const api=await import('https://nodellm.local/api.js'),chat=await import('https://nodellm.local/chat.js');
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const profile=await call('/api/profile');let id=null,fileId=null;
  const wait=async(check)=>{const deadline=performance.now()+30000;while(!await check()){if(performance.now()>deadline)throw Error('Attachment UI timeout');await new Promise(resolve=>setTimeout(resolve,100));}};
  const report=globalThis.__attachmentUiReport={passed:false,profileRestored:false};
  try{
    await wait(async()=>(await call('/api/capabilities')).runtimeReady);
    await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:'low'});
    id=(await call('/api/chats/archive','POST',{title:'Fixture documento nella chat'})).id;await chat.open(id);
    await wait(()=>!document.querySelector('#chat-effort').disabled);
    const effort=document.querySelector('#chat-effort');effort.value='1';effort.dispatchEvent(new Event('input'));effort.dispatchEvent(new Event('change'));
    for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();
    const data=new DataTransfer();data.items.add(new File(['Il budget approvato per il progetto Delta è di 1200 euro.'],'fixture-chat.txt',{type:'text/plain'}));
    const input=document.querySelector('#attachment-file');input.files=data.files;input.dispatchEvent(new Event('change'));
    await wait(()=>document.querySelector('#attachment-draft').textContent.includes('Ready'));
    document.querySelector('#prompt').value='Quanto è il budget approvato per il progetto Delta? Rispondi brevemente.';
    await document.querySelector('#composer').onsubmit({preventDefault(){}});
    const page=await call(`/api/chats/${id}/rows/0`),user=page.messages[0];fileId=user.attachments?.[0]?.id;
    const answer=document.querySelector('#messages > .assistant .answer')?.textContent || '';
    report.records=page.messages;report.errors=[...document.querySelectorAll('#messages > .error')].map(row=>row.textContent);
    const clock=document.querySelector('#messages > .user time');
    report.answer=answer;report.documentUsed=answer.includes('1200');report.attachmentPersisted=!!fileId;
    report.timestampPersisted=Number.isSafeInteger(user.createdAt) && clock?.dateTime===new Date(user.createdAt).toISOString();
    await chat.open(id);report.reopened=document.querySelector('#messages').textContent.includes('fixture-chat.txt');
    document.querySelector('#messages > .user .message-time summary').click();report.fullDateOnTap=document.querySelector('#messages > .user .message-time').open;
    await chat.reset();await call(`/api/chats/${id}`,'DELETE');id=null;
    try{await call(`/api/attachments/${fileId}`);report.fileRemovedWithChat=false;}catch{report.fileRemovedWithChat=true;}
    report.passed=['documentUsed','attachmentPersisted','timestampPersisted','reopened','fullDateOnTap','fileRemovedWithChat'].every(key=>report[key]);return report;
  }finally{
    await chat.reset();await call('/api/profile','PATCH',profile);report.profileRestored=true;
    if(id)await call(`/api/chats/${id}`,'DELETE');
    if(fileId)await call(`/api/attachments/${fileId}`,'DELETE').catch(()=>{});
    const effort=document.querySelector('#chat-effort');effort.value=String(['auto','low','medium','high'].indexOf(profile.thinkingEffort));effort.dispatchEvent(new Event('input'));
  }
};
'installed';

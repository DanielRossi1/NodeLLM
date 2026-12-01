// Isolated fixtures: exercises the production gesture/menu/archive, never modifies user chats.
window.__messageHoldSmoke=async()=>{
  const api=await import('/api.js'),chat=await import('/chat.js');
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const profile=await call('/api/profile'),report=window.__messageHoldReport={passed:false,profileRestored:false};let id=null;
  const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
  const row=index=>document.querySelector(`#messages > .message[data-action-index="${index}"]`);
  const menu=()=>document.querySelector('#message-menu');
  const gesture=(name,target,extra={})=>target.dispatchEvent(new PointerEvent(name,{bubbles:true,pointerType:'touch',pointerId:7,isPrimary:true,clientX:40,clientY:160,...extra}));
  const close=()=>menu().dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}));
  const open=index=>row(index).dispatchEvent(new KeyboardEvent('keydown',{key:'F10',shiftKey:true,bubbles:true}));
  const choose=label=>[...menu().querySelectorAll('button')].find(button=>button.textContent===label);
  const originalPost=window.MessagePort?.prototype.postMessage,originalFetch=window.fetch;let admissions=0;
  const track=path=>{if(['/api/jobs','/api/conversations/runs'].includes(path))admissions++;};
  if(originalPost)MessagePort.prototype.postMessage=function(data,...args){try{const item=JSON.parse(data);if(item.method==='POST')track(item.path);}catch{}return originalPost.call(this,data,...args);};
  window.fetch=(path,options)=>{if(options?.method==='POST')track(path);return originalFetch(path,options);};
  try {
    await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true});
    let header=await call('/api/chats/archive','POST',{title:'Fixture pressione lunga'});id=header.id;
    const records=[{type:'user',text:'Domanda da eliminare',createdAt:Date.now()},
      {type:'tool',text:'Result storico inerte',toolRunId:crypto.randomUUID(),complete:true},
      {type:'assistant',text:'Risposta da eliminare con [link](https://example.org) e `codice`.',complete:true},
      {type:'user',text:'Domanda da conservare'}, {type:'assistant',text:'Risposta da conservare',complete:true,runId:crypto.randomUUID()}];
    header=await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages:records});await chat.open(id);await pause(150);
    report.noDots=!document.querySelector('.message-options');report.timePreserved=!!row(0).querySelector('.message-time');
    row(0).click();report.tapDoesNotOpen=!menu().open;
    gesture('pointerdown',row(0));gesture('pointerup',row(0));await pause(650);report.shortPressDoesNotOpen=!menu().open;
    gesture('pointerdown',row(0));gesture('pointermove',row(0),{clientX:70});await pause(650);report.moveCancels=!menu().open;
    gesture('pointerdown',row(0));document.querySelector('#chat-scroll').dispatchEvent(new Event('scroll'));await pause(650);report.scrollCancels=!menu().open;
    gesture('pointerdown',row(0).querySelector('summary'));await pause(650);report.timeControlExcluded=!menu().open;
    gesture('pointerdown',row(2).querySelector('a'));await pause(650);report.linkExcluded=!menu().open;
    gesture('pointerdown',row(0));await pause(650);report.longPressOpens=menu().open && !!choose('Delete') && !!choose('Edit and resend');
    const bounds=menu().getBoundingClientRect();report.menuWithinViewport=bounds.left>=0 && bounds.top>=0 && bounds.right<=innerWidth && bounds.bottom<=innerHeight;
    report.selected=!!row(0).dataset.actionOpen;close();report.escapeRestoresFocus=!menu().open && document.activeElement===row(0) && !row(0).dataset.actionOpen;
    open(0);await choose('Edit and resend').onclick();const edit=document.querySelector('#message-edit');report.editAvailable=edit.open && edit.querySelector('textarea').value===records[0].text;
    edit.querySelector('[data-edit-cancel]').click();report.editCancelNoSend=admissions===0;
    row(2).dispatchEvent(new MouseEvent('contextmenu',{bubbles:true,cancelable:true,clientX:30,clientY:180}));report.rightClickOpens=menu().open && !!choose('Regenerate');close();
    open(0);await choose('Delete').onclick();const deletion=document.querySelector('#message-delete');report.deleteConfirmation=deletion.open && document.activeElement===deletion.querySelector('[data-delete-cancel]');
    deletion.querySelector('[data-delete-cancel]').click();report.cancelPreserves=Number(document.querySelector('#messages').dataset.totalMessages)===5;
    open(0);await choose('Delete').onclick();await deletion.querySelector('[data-delete-confirm]').onclick();await pause(150);
    const kept=(await call(`/api/chats/${id}/rows/0`)).messages,meta=await call(`/api/chats/${id}`);
    report.exchangeRemoved=kept.length===2 && JSON.stringify(kept)===JSON.stringify(records.slice(3));report.contextDetached=meta.contextEdited===true;
    report.noAutomaticSend=admissions===0;await chat.open(id);await pause(100);report.reopen=Number(document.querySelector('#messages').dataset.totalMessages)===2 && !document.querySelector('#messages').textContent.includes('da eliminare');
    open(1);await choose('Delete').onclick();await deletion.querySelector('[data-delete-confirm]').onclick();await pause(100);
    report.emptyChatWorks=Number(document.querySelector('#messages').dataset.totalMessages)===0 && !document.querySelector('#welcome').hidden;
    report.passed=Object.entries(report).filter(([key])=>!['passed','profileRestored'].includes(key)).every(([,value])=>value===true);return report;
  }finally{
    if(originalPost)MessagePort.prototype.postMessage=originalPost;window.fetch=originalFetch;
    await chat.reset();await call('/api/profile','PATCH',profile);report.profileRestored=true;if(id)await call(`/api/chats/${id}/family`,'DELETE');
  }
};
'installed';

// Fixture-only integration, usable in native WebView and authenticated LAN browser.
window.__chatActionsSmoke=async()=>{
  const api=await import(new URL('/api.js',location)),chat=await import(new URL('/chat.js',location));
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const report=window.__chatActionsReport={passed:false,profileRestored:false};
  const profile=await call('/api/profile'),clipboard=Object.getOwnPropertyDescriptor(navigator,'clipboard');let id=null;
  const wait=async(check,ms=180000)=>{const end=performance.now()+ms;while(!await check()){if(performance.now()>end)throw Error('Chat actions UI timeout');await new Promise(r=>setTimeout(r,100));}};
  const menu=()=>document.querySelector('#message-menu');
  const button=index=>document.querySelector(`#messages > .message[data-action-index="${index}"]`);
  const open=index=>button(index).dispatchEvent(new KeyboardEvent('keydown',{key:'F10',shiftKey:true,bubbles:true}));
  const choose=label=>[...menu().querySelectorAll('button')].find(item=>item.textContent===label);
  const portPost=window.MessagePort?.prototype.postMessage,fetchOriginal=window.fetch,observed=[];
  const observe=(path,body)=>{if(['/api/jobs','/api/conversations/runs'].includes(path))observed.push(JSON.parse(body));};
  if(portPost)MessagePort.prototype.postMessage=function(data,...args){try{const item=JSON.parse(data);if(item.kind==='request' && item.method==='POST')observe(item.path,item.body);}catch{}return portPost.call(this,data,...args);};
  window.fetch=(path,options)=>{if(options?.method==='POST')observe(path,options.body);return fetchOriginal(path,options);};
  try{
    await wait(async()=>(await call('/api/capabilities')).runtimeReady);
    await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:'low'});
    await wait(()=>!document.querySelector('#chat-effort').disabled,30000);
    const effort=document.querySelector('#chat-effort');effort.value='1';effort.dispatchEvent(new Event('input'));effort.dispatchEvent(new Event('change'));
    for(const toggle of document.querySelectorAll('[data-tool]'))if(toggle.getAttribute('aria-pressed')==='true')toggle.click();
    const header=await call('/api/chats/archive','POST',{title:'Fixture versioni della chat'});id=header.id;
    const rows=[{type:'user',text:'Mi chiamo Iris. Rispondi solo OK.'},{type:'tool',text:'Result storico, non eseguire.',toolRunId:crypto.randomUUID()},
      {type:'assistant',text:'<think>Reasoning privato</think>OK',complete:true,runId:crypto.randomUUID()},
      {type:'user',text:'Calcola 3+4. Rispondi soltanto con il numero.'},{type:'assistant',text:'7',complete:true}];
    const original=await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages:rows});await chat.open(id);
    report.legacyWithoutFakeDates=!document.querySelector('#messages time');
    Object.defineProperty(navigator,'clipboard',{configurable:true,value:{writeText:async text=>{report.copied=text;}}});
    open(2);await choose('Copy').onclick();report.copyFinalOnly=report.copied==='OK';
    Object.defineProperty(navigator,'clipboard',{configurable:true,value:{writeText:async()=>{throw Error('Denied');}}});
    open(2);await choose('Copy').onclick();report.clipboardFailureVisible=document.querySelector('#message-actions-note').textContent.includes('Copy is unavailable');
    button(2).focus();button(2).dispatchEvent(new KeyboardEvent('keydown',{key:'F10',shiftKey:true,bubbles:true}));
    report.keyboardMenu=menu().open && document.activeElement===menu().querySelector('button');
    menu().dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}));
    report.escapeRestoresFocus=!menu().open && document.activeElement===button(2);
    open(4);const regenerating=choose('Regenerate').onclick();await wait(()=>chat.busy(),5000);
    report.busyGuards=document.querySelector('#history-toggle').disabled && [...document.querySelectorAll('#messages > .message')].every(item=>item.dataset.actions==='false');
    await regenerating;const family=await call(`/api/chats/${id}/branches`);const regen=family.branches.find(item=>item.id!==id);
    const regenRows=(await call(`/api/chats/${regen.id}/rows/0`)).messages;
    report.regeneratedAnswer=document.querySelector('#messages > .assistant:last-child .answer')?.textContent||'';
    report.regeneration=report.regeneratedAnswer.includes('7') && !document.querySelector('#messages > .error');
    report.originalUnchanged=(await call(`/api/chats/${id}`)).version===original.version && JSON.stringify((await call(`/api/chats/${id}/rows/0`)).messages)===JSON.stringify(rows);
    report.observedNewJobs=observed.length;report.noOldRunReuse=regenRows.slice(0,4).every(row=>!row.runId) && observed.length>0 && observed.every(body=>!body.previousRun);
    open(3);await choose('Edit and resend').onclick();const editor=document.querySelector('#message-edit');
    editor.querySelector('textarea').value='Calcola 9+1. Rispondi soltanto con il numero.';await editor.querySelector('form').onsubmit({preventDefault(){}});
    report.editedAnswer=document.querySelector('#messages > .assistant:last-child .answer')?.textContent||'';
    report.editResends=report.editedAnswer.includes('10') && !document.querySelector('#messages > .error');
    report.observedNewJobs=observed.length;report.noOldRunReuse=report.noOldRunReuse && observed.length===2 && observed.every(body=>!body.previousRun);
    const versions=document.querySelector('#chat-versions select');report.threeVersions=versions.options.length===3;
    versions.value=id;await versions.onchange();report.selectOriginal=document.querySelectorAll('#messages > .message').length===5 && [...document.querySelectorAll('#messages > .user')].at(-1)?.textContent.includes('3+4');
    await chat.open(regen.id);report.reopenVersion=document.querySelector('#chat-versions select').value===regen.id && document.querySelector('#messages').textContent.includes('7');
    document.querySelector('#history-toggle').click();await wait(()=>[...document.querySelectorAll('.history-entry')].some(item=>item.textContent==='Fixture versioni della chat'),30000);
    report.oneDrawerEntry=[...document.querySelectorAll('.history-entry')].filter(item=>item.textContent==='Fixture versioni della chat').length===1;document.querySelector('#history-close').click();
    report.passed=['legacyWithoutFakeDates','copyFinalOnly','clipboardFailureVisible','keyboardMenu','escapeRestoresFocus','busyGuards','regeneration','originalUnchanged','noOldRunReuse','editResends','threeVersions','selectOriginal','reopenVersion','oneDrawerEntry'].every(key=>report[key]);return report;
  }finally{
    if(portPost)MessagePort.prototype.postMessage=portPost;window.fetch=fetchOriginal;
    if(clipboard)Object.defineProperty(navigator,'clipboard',clipboard);else delete navigator.clipboard;
    await chat.reset();await call('/api/profile','PATCH',profile);report.profileRestored=true;
    if(id)await call(`/api/chats/${id}/family`,'DELETE');
    const effort=document.querySelector('#chat-effort');effort.value=String(['auto','low','medium','high'].indexOf(profile.thinkingEffort));effort.dispatchEvent(new Event('input'));
  }
};
'installed';

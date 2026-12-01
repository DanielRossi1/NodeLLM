// Target fixture: real production job and archive, only its sampling is made deterministic.
window.__jobRecovery=async(phase,saved=null)=>{
  const api=await import('/api.js'),chat=await import('/chat.js'),tools=await import('/tool-controls.js');
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const wait=async(check,ms=180000)=>{const deadline=performance.now()+ms;while(!await check()){if(performance.now()>deadline)throw Error('Job recovery timeout');await new Promise(resolve=>setTimeout(resolve,100));}};
  const rows=async state=>(await call(`/api/chats/${state.chatId}/rows/0`)).messages;
  const digest=async text=>[...new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(text)))].map(byte=>byte.toString(16).padStart(2,'0')).join('');
  await wait(()=>api.connected(),15000);
  if(phase==='setup') {
    if(chat.busy())throw Error('A conversation is already active; do not cancel user work');
    const state=window.__jobRecoveryState={originalProfile:await call('/api/profile'),tools:[...document.querySelectorAll('[data-tool]')].map(button=>[button.dataset.tool,button.getAttribute('aria-pressed')])};
    state.title=`Fixture job recovery ${crypto.randomUUID()}`;
    state.prompt=`Test ${state.title}: scrivi i numeri da 1 a 1000 in ordine, uno per riga, senza saltarne nessuno e senza spiegazioni.`;
    const original=MessagePort.prototype.postMessage;state.admissions=0;
    MessagePort.prototype.postMessage=function(raw,...args){
      try{const message=JSON.parse(raw);
        if(message.kind==='request'&&message.method==='POST'&&message.path==='/api/jobs'){
          const body=JSON.parse(message.body);if(body.messages?.some(row=>row.content===state.prompt)){
            state.admissions++;body.parameters={...body.parameters,temperature:0,seed:42,maximumTokens:1024};message.body=JSON.stringify(body);raw=JSON.stringify(message);
          }
        }
      }catch{}return original.call(this,raw,...args);
    };
    window.__jobRecoveryRestore=()=>{MessagePort.prototype.postMessage=original;};
    await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:'low'});
    await wait(()=>!document.querySelector('#chat-effort').disabled,15000);
    const effort=document.querySelector('#chat-effort');effort.value='1';effort.dispatchEvent(new Event('input'));effort.dispatchEvent(new Event('change'));await tools.flush();
    for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();
    if(tools.mode().length)throw Error('Fixture requires a plain job without tools');
    state.chatId=(await call('/api/chats/archive','POST',{title:state.title})).id;await chat.open(state.chatId);
    document.querySelector('#prompt').value=state.prompt;
    window.__jobRecoveryPromise=document.querySelector('#composer').onsubmit({preventDefault(){}});
    await wait(async()=>{
      const answer=(await rows(state)).find(row=>row.jobId&&row.outputStarted);
      if(answer){state.jobId=answer.jobId;state.savedCharacters=answer.text.length;state.savedPrefixHash=await digest(answer.text);return true;}return false;
    });
    const job=await call(`/api/jobs/${state.jobId}`);
    if(job.state!=='RUNNING')throw Error('Job finished before reload/kill; no running recovery was tested');
    if(state.admissions!==1)throw Error('Expected exactly one admission');
    return state;
  }
  if(phase==='verify-reload'||phase==='verify-kill') {
    let admissions=0;const original=MessagePort.prototype.postMessage;
    MessagePort.prototype.postMessage=function(raw,...args){try{const message=JSON.parse(raw);if(message.kind==='request'&&message.method==='POST'&&message.path==='/api/jobs')admissions++;}catch{}return original.call(this,raw,...args);};
    try{
      await chat.open(saved.chatId);await wait(()=>!chat.busy());
      const archive=await rows(saved),answer=archive.find(row=>row.jobId===saved.jobId);
      if(!answer)throw Error('Same job ID missing from archive');
      const before=answer.text;await chat.open(saved.chatId);await wait(()=>!chat.busy());
      const again=(await rows(saved)).find(row=>row.jobId===saved.jobId);
      const common={sameJob:true,noReplay:admissions===0,oneUser:archive.filter(row=>row.type==='user').length===1,oneAnswer:archive.filter(row=>row.type==='assistant').length===1,
        savedPartial:saved.savedCharacters>0,stableReopen:again.text===before,noPendingChat:!chat.busy()};
      if(phase==='verify-kill')return {...common,interrupted:answer.jobState==='INTERRUPTED',partialPreserved:answer.text.length>=saved.savedCharacters&&await digest(answer.text.slice(0,saved.savedCharacters))===saved.savedPrefixHash,visibleInterrupted:document.querySelector('#messages').textContent.includes('Response interrupted')};
      const result=await call(`/api/jobs/${saved.jobId}`);
      return {...common,completed:answer.complete&&answer.jobState==='COMPLETED',exactOutput:answer.text===result.output,notDuplicated:answer.text.length===result.output.length};
    }finally{MessagePort.prototype.postMessage=original;}
  }
  if(phase==='cleanup') {
    window.__jobRecoveryRestore?.();
    if(saved.chatId){const header=await call(`/api/chats/${saved.chatId}`);if(header.title!==saved.title)throw Error('Refuse to delete an unrelated chat');await chat.reset();await call(`/api/chats/${saved.chatId}/family`,'DELETE');}
    await call('/api/profile','PATCH',saved.originalProfile);
    for(const [id,pressed]of saved.tools){const button=document.querySelector(`[data-tool="${id}"]`);if(button&&!button.disabled&&button.getAttribute('aria-pressed')!==pressed)button.click();}
    const effort=document.querySelector('#chat-effort');effort.value=String(['auto','low','medium','high'].indexOf(saved.originalProfile.thinkingEffort));effort.dispatchEvent(new Event('input'));
    return true;
  }
};
'installed';

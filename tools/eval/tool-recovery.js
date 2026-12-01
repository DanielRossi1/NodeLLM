window.__toolRecovery=async(phase,saved=null)=>{
  const api=await import('/api.js'),chat=await import('/chat.js');
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const wait=async(check,ms=120000)=>{const deadline=performance.now()+ms;while(!await check()){if(performance.now()>deadline)throw Error('Recovery timeout');await new Promise(resolve=>setTimeout(resolve,100));}};
  if(phase==='setup'){
    const originalProfile=await call('/api/profile');
    const tools=[...document.querySelectorAll('[data-tool]')].map(button=>[button.dataset.tool,button.getAttribute('aria-pressed')]);
    const state=window.__toolRecoveryState={originalProfile,tools};await chat.reset();
    const prompt='Usa lo strumento Python per eseguire print(237*19). Poi rispondi con il risultato.';
    window.__toolRecoveryRestore=window.__toolFixture(prompt,state);
    await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:'low',approvalMode:'ask'});
    await wait(async()=>(await call('/api/capabilities')).models.some(model=>model.tools));
    await wait(()=>!document.querySelector('#chat-approvals').disabled,10000);
    for(const [id,value]of [['chat-effort','1'],['chat-approvals','0']]){const input=document.querySelector(`#${id}`);input.value=value;input.dispatchEvent(new Event('input'));input.dispatchEvent(new Event('change'));}
    for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();
    const code=document.querySelector('[data-tool="code.execute"]');await wait(()=>!code.disabled,10000);code.click();
    state.chatId=(await call('/api/chats/archive','POST',{title:'Fixture ripresa tool dopo arresto'})).id;await chat.open(state.chatId);
    document.querySelector('#prompt').value=prompt;
    window.__toolRecoveryPromise=document.querySelector('#composer').onsubmit({preventDefault(){}});
    await wait(()=>!!document.querySelector('[data-tool-approval="true"]'));
    state.runId=(await call(`/api/chats/${state.chatId}/rows/0`)).messages.find(message=>message.type==='assistant' && message.runId).runId;
    const run=await call(`/api/conversations/runs/${state.runId}`);state.toolId=run.activeTool;
    const tool=await call(`/api/tools/runs/${state.toolId}`);if(tool.state!=='WAITING_APPROVAL' || tool.result)throw Error('Fixture did not stop before execution');
    state.createdAt=run.createdAt;return state;
  }
  if(phase==='verify'){
    const run=await call(`/api/conversations/runs/${saved.runId}`);
    const profile=await call('/api/profile');let absent=false;try{await call(`/api/tools/runs/${saved.toolId}`);}catch(error){absent=/404|non disponibile|Not found/i.test(error.message);}
    await chat.open(saved.chatId);await wait(()=>!chat.busy(),10000);
    return {interrupted:run.state==='INTERRUPTED',sameRun:run.createdAt===saved.createdAt,
      noResult:!run.events.some(event=>event.type==='tool_end'),brokerAbsent:absent,
      profilePersisted:profile.approvalMode==='ask' && profile.thinkingEffort==='low' && profile.historyEnabled,
      cardInterrupted:document.querySelector('.tool-card')?.textContent.includes('Interrupted'),
      noApproval:!document.querySelector('[data-tool-approval]'),
      explicitError:document.querySelector('.error')?.textContent.includes('not run again'),
      noPendingChat:!chat.busy()};
  }
  if(phase==='cleanup'){
    window.__toolRecoveryRestore?.();await chat.reset();await call('/api/profile','PATCH',saved.originalProfile);
    if(saved.chatId)await call(`/api/chats/${saved.chatId}/family`,'DELETE');
    for(const [id,pressed]of saved.tools){const button=document.querySelector(`[data-tool="${id}"]`);if(button && button.getAttribute('aria-pressed')!==pressed)button.click();}
    for(const [id,key,values]of [['chat-effort','thinkingEffort',['auto','low','medium','high']],['chat-approvals','approvalMode',['ask','auto_read','auto_allowed']]]){const input=document.querySelector(`#${id}`);input.value=String(values.indexOf(saved.originalProfile[key]));input.dispatchEvent(new Event('input'));}
    return true;
  }
};
'installed';

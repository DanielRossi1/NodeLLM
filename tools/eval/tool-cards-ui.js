window.__toolCardsSmoke=async(reasoned=false)=>{
  const api=await import(new URL('/api.js',location)),chat=await import(new URL('/chat.js',location));
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const profile=await call('/api/profile'),native=location.origin==='https://nodellm.local';
  const selected=[...document.querySelectorAll('[data-tool]')].map(button=>[button.dataset.tool,button.getAttribute('aria-pressed')]);
  const report=window.__toolCardsReport={passed:false,profileRestored:false,native};const ids=[];
  if(reasoned && native)report.fixtureMaximumTokens=512;
  const wait=async(check,ms=150000)=>{const end=performance.now()+ms;while(!await check()){if(performance.now()>end)throw Error('Tool card UI timeout');await new Promise(resolve=>setTimeout(resolve,80));}};
  const prompt='Usa lo strumento Python per eseguire print(237*19). Poi rispondi con il risultato.';
  const restore=window.__toolFixture(prompt,report);
  const rows=async id=>{const header=await call(`/api/chats/${id}`);return header.paged?(await call(`/api/chats/${id}/rows/0`)).messages:header.messages;};
  const frame=()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));
  try{
    await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:reasoned && native?'medium':'low',approvalMode:'ask'});
    await wait(()=>!document.querySelector('#chat-approvals').disabled,10000);
    for(const [id,value] of [['chat-effort',reasoned && native?'2':'1'],['chat-approvals','0']]){const input=document.querySelector(`#${id}`);input.value=value;input.dispatchEvent(new Event('input'));input.dispatchEvent(new Event('change'));}
    for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();
    await wait(async()=>(await call('/api/capabilities')).models.some(model=>model.tools),120000);
    const code=document.querySelector('[data-tool="code.execute"]');await wait(()=>!code.disabled,10000);code.click();
    const send=async()=>{
      const header=await call('/api/chats/archive','POST',{title:'Fixture schede strumenti'});ids.push(header.id);await chat.open(header.id);
      document.querySelector('#prompt').value=prompt;
      return {id:header.id,promise:document.querySelector('#composer').onsubmit({preventDefault(){}})};
    };
    if(native){
      const first=await send();await wait(()=>!!document.querySelector('[data-tool-approval="true"]'));
      const card=document.querySelector('.tool-card');report.pendingVisible=card.textContent.includes('print') && card.textContent.includes('Waiting for master') && document.querySelector('.assistant')?.hidden;
      card.open=true;const summary=card.querySelector('summary');summary.focus({preventScroll:true});chat.paint();await frame();report.openFocusStable=card.open && document.activeElement===summary;
      await document.querySelector('[data-tool-approval="true"]').onclick();await first.promise;await frame();
      report.finalAnswer=[...document.querySelectorAll('.assistant .answer')].at(-1)?.textContent || '';
      const loaded=await rows(first.id);report.savedStructured=loaded.some(message=>message.type==='tool' && message.toolDetails?.output.includes('4503'));
      const completed=document.querySelector('.tool-card');report.completedCard=completed.textContent.includes('4503') && completed.textContent.includes('Completed');
      report.reasoningPersisted=loaded.some(message=>message.type==='assistant' && typeof message.reasoning==='string');
      report.actualReasoning=loaded.find(message=>message.type==='assistant')?.reasoning?.length>0;
      report.reasoningPanel=!!document.querySelector('.assistant .reasoning');
      report.noSecondApproval=!document.querySelector('[data-tool-approval]');
      await chat.reset();await chat.open(first.id);report.reopened=!!document.querySelector('.tool-card') && !document.querySelector('[data-tool-approval]');
      const deny=await send();await wait(()=>!!document.querySelector('[data-tool-approval="false"]'));await document.querySelector('[data-tool-approval="false"]').onclick();
      await wait(()=>document.querySelector('.tool-card')?.textContent.includes('Cancelled'));
      if(chat.busy())await document.querySelector('#stop-generation').onclick();await deny.promise;report.denied=!!document.querySelector('.tool-card')?.textContent.includes('Cancelled') && !document.querySelector('[data-tool-approval]');
      report.passed=report.pendingVisible && report.openFocusStable && report.finalAnswer.includes('4503') && report.savedStructured && report.completedCard && report.noSecondApproval && report.reopened && report.denied;
    }else{
      // A real client waits for the phone master; it cannot approve its own ASK tool.
      const remote=await send();await wait(()=>!!document.querySelector('.tool-card'));
      report.remoteWaiting=document.querySelector('.tool-card').textContent.includes('Waiting for master') && document.querySelector('.assistant')?.hidden;
      report.remoteCannotApprove=!document.querySelector('[data-tool-approval]');
      const pending=(await rows(remote.id)).find(message=>message.type==='assistant' && message.runId)?.runId;
      report.remoteRun= pending;await document.querySelector('#stop-generation').onclick();await remote.promise;
      report.passed=report.remoteWaiting && report.remoteCannotApprove;
    }
    const header=await call('/api/chats/archive','POST',{title:'Fixture fonti strumenti'});ids.push(header.id);
    await call(`/api/chats/${header.id}/messages`,'POST',{expectedVersion:header.version,messages:[{type:'tool',text:'Fixture fonte',complete:true,toolDetails:{name:'web.search',arguments:{query:'<script>literal</script>'},state:'COMPLETED',approval:'AUTHORIZED',startedAt:1000,endedAt:1100,output:'<img src=x onerror=alert(1)>',sources:[{title:'Documentazione',url:'https://example.com/page'},{title:'Non sicura',url:'javascript:alert(1)'}]}}]});
    await chat.open(header.id);const sourceCard=document.querySelector('.tool-card');sourceCard.open=true;
    report.safeSources=sourceCard.querySelectorAll('a').length===1 && sourceCard.querySelector('a').rel==='noopener noreferrer';
    report.literalContent=!sourceCard.querySelector('script,img') && sourceCard.textContent.includes('<img');
    report.passed &&=report.safeSources && report.literalContent;
    if(native)report.passed &&=report.reasoningPersisted && report.reasoningPanel && (!reasoned || report.actualReasoning);return report;
  }finally{
    restore();if(chat.busy())await document.querySelector('#stop-generation').onclick();await chat.reset();await call('/api/profile','PATCH',profile);report.profileRestored=true;
    for(const id of ids)await call(`/api/chats/${id}/family`,'DELETE');
    for(const [tool,pressed] of selected){const button=document.querySelector(`[data-tool="${tool}"]`);if(button && button.getAttribute('aria-pressed')!==pressed)button.click();}
    for(const [id,key,values]of [['chat-effort','thinkingEffort',['auto','low','medium','high']],['chat-approvals','approvalMode',['ask','auto_read','auto_allowed']]]){const input=document.querySelector(`#${id}`);input.value=String(values.indexOf(profile[key]));input.dispatchEvent(new Event('input'));}
  }
};
'installed';

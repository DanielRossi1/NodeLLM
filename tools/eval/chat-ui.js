// Test only: drives the installed composer and observes requests without changing them.
globalThis.__chatUiSmoke = async (modelId,python=false) => {
  const native=await import('https://nodellm.local/native.js'), chat=await import('https://nodellm.local/chat.js');
  const json=reply=>{const data=JSON.parse(reply.body);if(reply.status>=400)throw Error(`${reply.status}: ${data.message}`);return data;};
  const request=async(method,path,body)=>json(await native.request(method,path,body ? JSON.stringify(body) : ''));
  const wait=async(check,limit=300000)=>{const end=performance.now()+limit;while(!await check()){if(performance.now()>end)throw Error('UI smoke timeout');await new Promise(r=>setTimeout(r,200));}};
  await wait(async()=>!(await request('GET','/api/admin/models')).task?.state?.includes('LOADING'),120000);
  if(modelId){await request('POST',`/api/admin/models/${modelId}/load`,{});await wait(async()=>(await request('GET','/api/admin/models')).task?.state!=='LOADING',120000);}
  document.querySelector('#main-nav [data-view=models]').click();
  document.querySelector('#main-nav [data-view=chat]').click(); // Normal navigation rebind, without replacing app code.
  const profile=await request('GET','/api/profile');
  const originalPost=MessagePort.prototype.postMessage;
  const observed=[], turns=[], runIds=[], ports=new Set(), pending=new Map();let id=null;
  const report=globalThis.__chatUiReport={observed,turns,runIds,originalProfileRestored:false};
  const reply=event=>{try{const message=JSON.parse(event.data),path=pending.get(message.id);if(message.kind==='reply' && path){pending.delete(message.id);if(path==='/api/conversations/runs' && message.status===202)runIds.push(JSON.parse(message.body).id);}}catch{}};
  MessagePort.prototype.postMessage=function(data,...args){
    if(!ports.has(this)){ports.add(this);this.addEventListener('message',reply);}
    try{const message=JSON.parse(data);if(message.kind==='request' && message.method==='POST' && ['/api/jobs','/api/conversations/runs'].includes(message.path)){observed.push({path:message.path,body:JSON.parse(message.body)});pending.set(message.id,message.path);}}catch{}
    return originalPost.call(this,data,...args);
  };
  const approvalTimer=setInterval(()=>{const button=document.querySelector('[data-tool-approval="true"]');if(button && !button.disabled && /7319|7320/.test(button.closest('.message')?.querySelector('.tool-body pre')?.textContent||''))button.click();},100);
  const tool=()=>document.querySelector('[data-tool="code.run"]');
  async function send(text,enabled){
    if(enabled && tool().disabled)throw Error('Code option is disabled despite verified model capability');
    if((tool().getAttribute('aria-pressed')==='true')!==enabled)tool().click();
    const input=document.querySelector('#prompt');input.value=text;
    await document.querySelector('#composer').onsubmit({preventDefault(){}});
    // Always-on tools (skills, chat search, questions) also send plain turns as runs; only Code requires the runs endpoint.
    if(enabled && observed.at(-1)?.path!=='/api/conversations/runs')throw Error('The selected tool mode did not reach the conversation endpoint');
    const answers=[...document.querySelectorAll('#messages > .assistant .answer')];
    const errors=[...document.querySelectorAll('#messages > .error')].map(row=>row.textContent);
    const answer=answers.at(-1)?.textContent || '';
    turns.push({text,answer,errors});return answer;
  }
  try {
    await chat.reset();
    id=(await request('POST','/api/chats/archive',{title:'Fixture continuità UI'})).id;
    await chat.open(id);
    await request('PATCH','/api/profile',{historyEnabled:false,instructions:''});
    report.fixtureOverrides=['historyEnabled=false','instructions empty','thinkingEffort=low'];
    const effort=document.querySelector('#chat-effort');await wait(()=>!effort.disabled,30000);
    effort.value='1';effort.dispatchEvent(new Event('input'));effort.dispatchEvent(new Event('change'));
    await wait(async()=>(await request('GET','/api/profile')).thinkingEffort==='low',10000);
    const caps=await request('GET','/api/capabilities');if(!caps.models.some(model=>model.tools))throw Error('Model attivo senza protocollo strumenti verificato');
    await send('Mi chiamo Iris e vivo a Roma. Ricorda questi due dati. Rispondi solo OK.',false);
    const recalled=await send('Quali nome e città ti ha comunicato l’utente nel primo messaggio? Elenca solo i due valori, senza chiamare strumenti.',true);
    await send('Il numero da ricordare è 7319. Rispondi solo OK.',false);
    const calculated=await send(`Usa ${python?'Python':'JavaScript'} per stampare il numero da ricordare più 1 con print. Poi dammi il risultato.`,true);
    const last=observed.at(-1), runs=[];
    for(const runId of runIds)runs.push(await request('GET',`/api/conversations/runs/${runId}`));
    return Object.assign(report,{runs,recallPassed:/Iris/i.test(recalled)&&/Roma/i.test(recalled),calculationPassed:calculated.includes('7320'),
      modelToolSandboxAnswer:runs.some(run=>run.events.some(event=>event.type==='tool_end' && (python?['python.execute','code.run']:['code.execute','code.run']).includes(event.data.tool) && event.data.result.output.includes('7320')))&&calculated.includes('7320'),
      // Plain turns are runs too: a continued run keeps the intervening turn in its server-side transcript.
      latestRequestRetainsInterveningPlainTurn:(last?.body.messages.some(message=>message.content.includes('7319')) && !last.body.previousRun) || (!!last?.body.previousRun && !!runs.at(-1)?.transcript?.some(message=>String(message.content).includes('7319'))),
      fixtureOnly:true});
  } finally {
    if(!document.querySelector('#stop-generation').hidden)document.querySelector('#stop-generation').click();
    await chat.reset();clearInterval(approvalTimer);MessagePort.prototype.postMessage=originalPost;
    ports.forEach(port=>port.removeEventListener('message',reply));
    if(tool()?.getAttribute('aria-pressed')==='true')tool().click();
    await request('PATCH','/api/profile',profile);report.originalProfileRestored=true;if(id)await request('DELETE',`/api/chats/${id}`);
    const effort=document.querySelector('#chat-effort');effort.value=String(['auto','low','medium','high'].indexOf(profile.thinkingEffort));effort.dispatchEvent(new Event('input'));
  }
};
'installed';

// One real model job, literal archive and final formula DOM; never changes model or its preset.
window.__mathModel=async(phase,saved=null)=>{
 const api=await import('/api.js'),chat=await import('/chat.js'),tools=await import('/tool-controls.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const wait=async fn=>{const until=performance.now()+30000;while(!await fn()){if(performance.now()>until)throw Error('Model math fixture timeout');await new Promise(r=>setTimeout(r,100));}};
 await wait(()=>api.connected());
 if(phase==='setup'){
  if(chat.busy()||document.querySelector('#prompt')?.value.trim())throw Error('Leave user work untouched');
  const state=window.__mathModelState={profile:await call('/api/profile'),tools:[...document.querySelectorAll('[data-tool]')].map(b=>[b.dataset.tool,b.getAttribute('aria-pressed')])};
  state.title=`Fixture matematica modello ${crypto.randomUUID()}`;
  state.prompt='A rectangle has perimeter 30 and one side 6. What is its area? In the final answer write the calculation as a LaTeX display formula delimited by \\[ and \\].';
  const caps=await call('/api/capabilities'),generation={...caps.models[0]?.defaultGeneration,seed:42,...window.__mathModelConfig};
  const fixture={temperature:generation.temperature??.6,topP:generation.topP??.95,maximumTokens:generation.maximumTokens??2048,seed:42};state.report={model:caps.models[0]?.id,...fixture};
  const original=MessagePort.prototype.postMessage;
  MessagePort.prototype.postMessage=function(raw,...rest){try{const m=JSON.parse(raw);if(m.kind==='request'&&m.method==='POST'&&m.path==='/api/jobs'){const body=JSON.parse(m.body);if(body.messages?.some(row=>row.content===state.prompt)){body.parameters={...body.parameters,...fixture};m.body=JSON.stringify(body);raw=JSON.stringify(m);}}}catch{}return original.call(this,raw,...rest);};
  try{
   await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:'',thinkingEffort:'low'});await wait(()=>!document.querySelector('#chat-effort').disabled);
   const effort=document.querySelector('#chat-effort');effort.value='1';effort.dispatchEvent(new Event('input'));effort.dispatchEvent(new Event('change'));await tools.flush();
   for(const b of document.querySelectorAll('[data-tool]'))if(b.getAttribute('aria-pressed')==='true')b.click();
   if(tools.mode().length)throw Error('Plain math job required');
   const header=await call('/api/chats/archive','POST',{title:state.title});state.chatId=header.id;await chat.open(header.id);
   document.querySelector('#prompt').value=state.prompt;await document.querySelector('#composer').onsubmit({preventDefault(){}});await document.fonts.ready;
   const rows=(await call(`/api/chats/${header.id}/rows/0`)).messages,answer=rows.find(row=>row.type==='assistant'),root=document.querySelector('#messages .assistant .answer');
   state.report.completed=answer?.complete===true;state.report.finishReason=answer?.finishReason;state.report.outputTruncated=answer?.finishReason==='LENGTH';state.report.limitNotice=!state.report.outputTruncated||document.querySelector('#messages').textContent.includes('limite di token');
   state.report.realJob=!!answer?.jobId;state.report.finalFormula=!!root?.querySelector('.katex');state.report.mathml=!!root?.querySelector('annotation');
   state.report.finalIncludes54=!!root?.textContent.includes('54');state.report.withinViewport=document.documentElement.scrollWidth<=innerWidth;
   state.report.passed=['completed','realJob','finalFormula','mathml','withinViewport','limitNotice'].every(key=>state.report[key]);return state;
  }finally{MessagePort.prototype.postMessage=original;}
 }
 if(phase==='cleanup'){
  await chat.reset();if(saved.chatId){const header=await call(`/api/chats/${saved.chatId}`);if(header.title!==saved.title)throw Error('Refuse unrelated deletion');await call(`/api/chats/${saved.chatId}/family`,'DELETE');}
  await call('/api/profile','PATCH',saved.profile);
  for(const[id,pressed]of saved.tools){const b=document.querySelector(`[data-tool="${id}"]`);if(b&&!b.disabled&&b.getAttribute('aria-pressed')!==pressed)b.click();}
  const effort=document.querySelector('#chat-effort');effort.value=String(['auto','low','medium','high'].indexOf(saved.profile.thinkingEffort));effort.dispatchEvent(new Event('input'));return true;
 }
};
'installed';

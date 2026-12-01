// Real UI/backend fixture, scoped to newly created prompt/chat; never sends from Use.
window.__promptSmoke=async()=>{
 const api=await import('/api.js'),chat=await import('/chat.js'),draft=await import('/chat-draft.js'),tools=await import('/tool-controls.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const wait=async(fn,ms=30000)=>{const end=performance.now()+ms;while(!await fn()){if(performance.now()>end)throw Error('Prompt UI timeout');await new Promise(r=>setTimeout(r,100));}};
 await wait(()=>api.connected());if(chat.busy())throw Error('Existing generation active: leave user work untouched');
 const report=window.__promptReport={passed:false},state=window.__promptState={profile:await call('/api/profile'),tools:[...document.querySelectorAll('[data-tool]')].map(b=>[b.dataset.tool,b.getAttribute('aria-pressed')])};
 const title=`Fixture preset ${crypto.randomUUID()}`,literal='Scrivi soltanto la parola ORCHIDEA. <script>window.__presetExecuted=true</script>';
 let admissions=0,submitted=null,patches=0;const native=document.body.dataset.native==='true',original=MessagePort.prototype.postMessage,fetchOriginal=window.fetch;
 const inspect=(method,path,body)=>{if(method==='POST'&&path==='/api/jobs'){admissions++;submitted=JSON.parse(body);}if(method==='PATCH'&&path==='/api/profile')patches++;};
 if(native)MessagePort.prototype.postMessage=function(raw,...rest){try{const m=JSON.parse(raw);if(m.kind==='request')inspect(m.method,m.path,m.body);}catch{}return original.call(this,raw,...rest);};
 else window.fetch=function(path,options={}){inspect(options.method||'GET',path,options.body);return fetchOriginal.call(this,path,options);};
 try{
  await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true,instructions:''});
  state.chatId=(await call('/api/chats/archive','POST',{title})).id;await chat.open(state.chatId);
  const item=await call('/api/prompts','POST',{title,text:literal,parameters:{temperature:0,seed:42,topP:.9,maximumTokens:16,thinkingEffort:'auto'}});state.promptId=item.id;
  document.querySelector('[data-view="profile"]').click();await wait(()=>document.querySelector('#prompt-list article'));
  document.querySelector('[data-preference-section="personalization"]')?.click();
  const card=[...document.querySelectorAll('#prompt-list article')].find(row=>row.querySelector('h3').textContent===title);if(!card)throw Error('Own prompt card absent');
  const use=[...card.querySelectorAll('button')].find(button=>button.textContent==='Use in chat');report.useAvailable=!!use;if(!use)throw Error('Draft hook unavailable');
  const before=admissions;use.click();await wait(()=>document.body.dataset.view==='chat'&&document.querySelector('#prompt').value===literal);
  report.literalDraft=document.querySelector('#prompt').value===literal;report.noAutoSend=admissions===before&&!chat.busy();report.inert=!window.__presetExecuted;report.cue=document.querySelector('#chat-preset').textContent.includes(title);
  document.querySelector('#chat-preset button').click();report.removable=document.querySelector('#chat-preset').hidden&&document.querySelector('#prompt').value===literal;
  await draft.receive({text:literal,presetId:item.id},{client:api.sessionClient(),busy:chat.busy,navigate(){},confirmReplace:()=>true});
  for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();await tools.flush();
  patches=0;await document.querySelector('#composer').onsubmit({preventDefault(){}});
  state.chatId=(await import('/chat-history.js')).versions().id;report.explicitSingleSend=admissions===before+1;report.pinned=submitted?.preset===item.id&&submitted.presetVersion===item.version;report.literalRequest=submitted?.messages.at(-1).content===literal;report.noProfileMutation=patches===0;report.consumed=document.querySelector('#chat-preset').hidden;
  // Backend precondition after edit: stale version cannot admit another job.
  await call(`/api/prompts/${item.id}`,'PUT',{title,text:literal,parameters:{temperature:.7,maximumTokens:16}});
  try{await call('/api/jobs','POST',{messages:[{role:'user',content:'Fixture stale preset'}],preset:item.id,presetVersion:item.version});report.staleRejected=false;}catch(error){report.staleRejected=error.status===409&&error.code==='PRESET_CHANGED';}
  report.passed=['useAvailable','literalDraft','noAutoSend','inert','cue','removable','explicitSingleSend','pinned','literalRequest','noProfileMutation','consumed','staleRejected'].every(key=>report[key]);return report;
 }finally{
  MessagePort.prototype.postMessage=original;window.fetch=fetchOriginal;
  if(state.chatId){await chat.reset();await call(`/api/chats/${state.chatId}/family`,'DELETE');}
  if(state.promptId)await call(`/api/prompts/${state.promptId}`,'DELETE');
  await call('/api/profile','PATCH',state.profile);
  for(const[id,pressed]of state.tools){const b=document.querySelector(`[data-tool="${id}"]`);if(b&&!b.disabled&&b.getAttribute('aria-pressed')!==pressed)b.click();}
  report.restored=true;
 }
};
'installed';

// Client-owned fixtures only; no profile, model, preset or admission changes.
window.__historyTitleSmoke=async()=>{
 const api=await import('/api.js'),chat=await import('/chat.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const report=window.__historyTitleReport={passed:false},prefix=`Rename-${crypto.randomUUID()}`;let id=null;
 const wait=async check=>{const end=performance.now()+15000;while(!await check()){if(performance.now()>end)throw Error('History title UI timeout');await new Promise(resolve=>setTimeout(resolve,60));}};
 const entries=()=>[...document.querySelectorAll('.history-entry')],menu=()=>document.querySelector('#history-menu'),dialog=()=>document.querySelector('#history-rename');
 const openMenu=()=>entries()[0].dispatchEvent(new KeyboardEvent('keydown',{key:'F10',shiftKey:true,bubbles:true}));
 const rename=()=>[...menu().querySelectorAll('button')].find(button=>button.textContent==='Rename');
 const input=()=>dialog().querySelector('input'),save=()=>dialog().querySelector('form');
 const profile=await call('/api/profile');if(!profile.historyEnabled)throw Error('Run with an isolated history-enabled client');
 const postOriginal=window.MessagePort?.prototype.postMessage,fetchOriginal=window.fetch;let admissions=0,profileWrites=0;
 const track=(method,path)=>{if(method==='POST' && ['/api/jobs','/api/conversations/runs'].includes(path))admissions++;if(method==='PATCH' && path==='/api/profile')profileWrites++;};
 if(postOriginal)MessagePort.prototype.postMessage=function(data,...args){try{const item=JSON.parse(data);track(item.method,item.path);}catch{}return postOriginal.call(this,data,...args);};
 window.fetch=(path,options)=>{track(options?.method,path);return fetchOriginal(path,options);};
 try {
  await chat.reset();let header=await call('/api/chats/archive','POST',{title:prefix});id=header.id;
  header=await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages:[{type:'user',text:'Fixture title original'}]});
  const child=await call(`/api/chats/${id}/fork`,'POST',{expectedVersion:header.version,index:0,mode:'edit',text:'Fixture title child'});
  document.querySelector('#history-toggle').click();document.querySelector('#history-search').value=prefix;document.querySelector('#history-search').dispatchEvent(new Event('input'));
  await wait(()=>entries().length===1);openMenu();report.contextAction=!!rename();rename().click();await wait(()=>dialog().open && !input().disabled);
  report.prefilled=input().value===prefix;dialog().querySelector('[data-title-cancel]').click();report.cancelNoChange=(await call(`/api/chats/${id}`)).title===prefix;
  openMenu();rename().click();await wait(()=>dialog().open && !input().disabled);
  input().value=`${prefix} Caffè <img> 🚀`;await save().onsubmit({preventDefault(){}});await wait(()=>!dialog().open && entries().length===1 && entries()[0].textContent.includes('Caffè'));
  report.literalTitle=entries()[0].children.length===0 && !document.querySelector('#history-list img');
  const family=await call(`/api/chats/${id}/branches`);report.sharedTitle=family.branches.length===2 && family.branches.every(item=>item.title===input().value);
  report.manifestUnchanged=(await call(`/api/chats/${id}`)).version===header.version;
  // Rename elsewhere after opening the form: optimistic title version must protect it.
  openMenu();rename().click();await wait(()=>dialog().open && !input().disabled);
  await call(`/api/chats/${child.id}/title`,'POST',{title:`${prefix} External`,expectedTitleVersion:1});input().value=`${prefix} Lost update`;
  await save().onsubmit({preventDefault(){}});report.conflictVisible=dialog().open && dialog().querySelector('[data-title-status]').textContent.includes('title has changed');
  dialog().dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}));report.escapeCloses=!dialog().open;
  window.dispatchEvent(new Event('nodellm:history'));await wait(()=>entries().length===1 && entries()[0].textContent.endsWith('External'));
  const search=document.querySelector('#history-search');search.value='external';search.dispatchEvent(new Event('input'));report.searchNewTitle=entries().length===1;
  await entries()[0].onclick();await wait(()=>!chat.busy());report.openRenamed=document.querySelector('#messages').textContent.includes('Fixture title child');
  report.noAdmissionOrProfileWrites=admissions===0 && profileWrites===0;
  report.passed=Object.entries(report).filter(([key])=>key!=='passed').every(([,value])=>value===true);return report;
 }finally {
  if(postOriginal)MessagePort.prototype.postMessage=postOriginal;window.fetch=fetchOriginal;
  document.querySelector('#history-close').click();await chat.reset();if(id)await call(`/api/chats/${id}/family`,'DELETE');
  report.profileUnchanged=JSON.stringify(await call('/api/profile'))===JSON.stringify(profile);
 }
};
'installed';

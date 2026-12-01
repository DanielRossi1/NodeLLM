// Owner-scoped search fixture: no model selection or inference; only temporary chats.
window.__historySearchSmoke=async()=>{
 const api=await import('/api.js'),chat=await import('/chat.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const wait=async(fn,ms=30000)=>{const end=performance.now()+ms;while(!await fn()){if(performance.now()>end)throw Error('History search UI timeout');await new Promise(r=>setTimeout(r,100));}};
 await wait(()=>api.connected());if(chat.busy()||document.querySelector('#prompt')?.value.trim())throw Error('Leave existing generation/draft untouched');
 const profile=await call('/api/profile'),ids=[],prefix=`Fixture ${crypto.randomUUID()}`,bodyWord=`Body-${crypto.randomUUID()}`;
 const report=window.__historySearchReport={passed:false},native=document.body.dataset.native==='true';
 let reads=0,bodyReads=0,searches=0;const original=MessagePort.prototype.postMessage,originalFetch=window.fetch;
 const inspect=(path,method)=>{if(path==='/api/chats'&&method==='GET')reads++;if(method==='GET'&&/\/rows\//.test(path))bodyReads++;if(path==='/api/chats/search')searches++;};
 if(native)MessagePort.prototype.postMessage=function(raw,...rest){try{const m=JSON.parse(raw);if(m.kind==='request')inspect(m.path,m.method);}catch{}return original.call(this,raw,...rest);};
 else window.fetch=function(path,options={}){inspect(path,options.method||'GET');return originalFetch.call(this,path,options);};
 const entries=()=>[...document.querySelectorAll('.history-entry')];
 const search=value=>{const field=document.querySelector('#history-search');field.value=value;field.dispatchEvent(new Event('input',{bubbles:true}));};
 try{
  await call('/api/profile','PATCH',{historyEnabled:true});
  for(const title of [`${prefix} Caffè 🚀`,`${prefix} Laboratorio`,`${prefix} Caffè archiviato`]){
   let header=await call('/api/chats/archive','POST',{title});ids.push(header.id);
   const messages=title.endsWith('Laboratorio')?Array.from({length:80},(_,index)=>({type:'user',text:index===79?bodyWord:`Earlier fixture ${index}`})):[{type:'user',text:bodyWord},{type:'assistant',text:'Fixture',complete:true}];
   for(let index=0;index<messages.length;index+=16)header=await call(`/api/chats/${header.id}/messages`,'POST',{expectedVersion:header.version,messages:messages.slice(index,index+16)});
  }
  const source=await call(`/api/chats/${ids[0]}`);
  const branch=await call(`/api/chats/${ids[0]}/fork`,'POST',{expectedVersion:source.version,index:0,mode:'edit',text:'Another fixture version'});
  await call(`/api/chats/${ids[2]}/family`,'PATCH',{archived:true});
  document.querySelector('#history-toggle').click();await wait(()=>entries().some(row=>row.textContent.startsWith(prefix)));
  document.querySelector('[data-history-filter="recent"]').click();await wait(()=>entries().filter(row=>row.textContent.startsWith(prefix)).length===2);
  const before=reads;search(`${prefix.toUpperCase()} CAFFE`);await new Promise(r=>setTimeout(r,150));
  report.unicodeCaseFold=entries().length===1&&entries()[0].textContent===`${prefix} Caffè 🚀`;report.familyUnique=entries().length===1;report.noFetchTyping=reads===before;
  const beforeBodies=bodyReads,beforeSearches=searches;search(bodyWord);
  await wait(()=>entries().length===1&&entries()[0].textContent===`${prefix} Laboratorio`&&document.querySelector('#history-status').textContent==='');
  report.bodySearch=true;report.serverPaged=searches-beforeSearches>=2;report.noBodyDownload=bodyReads===beforeBodies;report.currentFamilyOnly=entries().length===1;
  search(`${prefix} caffe`);document.querySelector('[data-history-filter="archived"]').click();await wait(()=>entries().length===1&&entries()[0].textContent.endsWith('archiviato'));report.archived=true;
  search('No matching title '+prefix);
  const drawer=document.querySelector('#history-drawer'),controls=[...drawer.querySelectorAll('button:not(:disabled),input:not(:disabled)')];
  const bounds=document.querySelector('#history-search').getBoundingClientRect();report.inputHeight=bounds.height;report.inputFits=bounds.height>=44&&bounds.left>=0&&bounds.right<=innerWidth;
  report.inputAccessible=controls.includes(document.querySelector('#history-search'))&&document.querySelector('label[for="history-search"]').textContent.includes('title');
  controls[0].focus();controls[0].dispatchEvent(new KeyboardEvent('keydown',{key:'Tab',shiftKey:true,bubbles:true}));report.focusTrap=document.activeElement===controls.at(-1);
  document.querySelector('#history-search').focus();document.querySelector('#history-search').dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}));report.escapeCloses=drawer.inert&&document.activeElement===document.querySelector('#history-toggle');
  document.querySelector('#history-toggle').click();await wait(()=>entries().some(row=>row.textContent.startsWith(prefix)));report.queryReset=document.querySelector('#history-search').value==='';
  document.querySelector('[data-history-filter="recent"]').click();await wait(()=>entries().filter(row=>row.textContent.startsWith(prefix)).length===2);
  search(`${prefix} laboratorio`);await entries()[0].onclick();await wait(()=>!chat.busy());report.opensMatch=document.querySelector('#messages').textContent.includes(bodyWord);
  report.passed=['unicodeCaseFold','familyUnique','noFetchTyping','bodySearch','serverPaged','noBodyDownload','currentFamilyOnly','archived','inputAccessible','inputFits','focusTrap','escapeCloses','queryReset','opensMatch'].every(key=>report[key]);return report;
 }finally{
  MessagePort.prototype.postMessage=original;window.fetch=originalFetch;
  document.querySelector('#history-close').click();await chat.reset();
  for(const id of ids){const header=await call(`/api/chats/${id}`);if(!header.title.startsWith(prefix))throw Error('Refuse unrelated fixture deletion');await call(`/api/chats/${id}/family`,'DELETE');}
  await call('/api/profile','PATCH',profile);report.profileRestored=true;
 }
};
'installed';

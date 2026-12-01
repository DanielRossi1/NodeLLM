window.__timelineSmoke=async()=>{
  const api=await import(new URL('/api.js',location)),chat=await import(new URL('/chat.js',location));
  const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
  const profile=await call('/api/profile'),originalTools=[...document.querySelectorAll('[data-tool]')].map(button=>[button.dataset.tool,button.getAttribute('aria-pressed')]);
  const report=window.__timelineReport={passed:false,profileRestored:false};let id=null;
  const wait=async(check,ms=120000)=>{const end=performance.now()+ms;while(!await check()){if(performance.now()>end)throw Error('Timeline UI timeout');await new Promise(r=>setTimeout(r,80));}};
  const frame=()=>new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>reject(Error('Viewport frames unavailable: unlock the phone before timeline checks.')),2500);
    requestAnimationFrame(()=>requestAnimationFrame(()=>{clearTimeout(timer);resolve();}));
  });
  const scroll=()=>document.querySelector('#chat-scroll'),list=()=>document.querySelector('#messages');
  const row=index=>list().querySelector(`[data-message-index="${index}"]`);
  const count=()=>list().querySelectorAll(':scope > .message').length;
  const tracker=new MutationObserver(()=>report.maximumMounted=Math.max(report.maximumMounted||0,count()));tracker.observe(list(),{childList:true});
  const move=async position=>{scroll().scrollTop=position;scroll().dispatchEvent(new Event('scroll'));await frame();};
  try{
    await frame(); // Fail before preferences/fixtures are changed if the app cannot draw.
    await wait(async()=>(await call('/api/capabilities')).runtimeReady);
    report.customScrollAnchor=getComputedStyle(scroll()).overflowAnchor==='none';
    if(!profile.historyEnabled)throw Error('Enable history explicitly before timeline checks; the harness never changes the profile.');
    await chat.reset();
    await wait(()=>!document.querySelector('#chat-effort').disabled,30000);
    for(const button of document.querySelectorAll('[data-tool]'))if(button.getAttribute('aria-pressed')==='true')button.click();
    let header=await call('/api/chats/archive','POST',{title:window.__timelineFixtureTitle||`Viewport-${crypto.randomUUID()}`});id=header.id;report.fixtureId=id;
    for(let start=0;start<2048;start+=16){
      const messages=Array.from({length:16},(_,offset)=>{
        const index=start+offset,body=`Fixture messaggio ${index} 🚀`;
        const text=index%2?`<think>Controllo ${index}</think>${body}${index%31===1?'\n```python\n'+('print(42)\n'.repeat(90))+'```':''}`:body+(index%47===0?'\nDettaglio documento.'.repeat(90):'');
        return {type:index%2?'assistant':'user',text,complete:true,createdAt:1791978000000+index};
      });header=await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages});
    }
    const originalPost=MessagePort.prototype.postMessage,originalFetch=window.fetch;let newJobs=0,pageDelayed=false;
    const delaying=path=>path===`/api/chats/${id}/rows/0`;
    MessagePort.prototype.postMessage=function(data,...args){
      try{const item=JSON.parse(data);if(item.method==='POST' && item.path==='/api/jobs')newJobs++;
        if(item.method==='GET' && delaying(item.path)){pageDelayed=true;setTimeout(()=>originalPost.call(this,data,...args),1200);return;}
      }catch{}return originalPost.call(this,data,...args);
    };
    window.fetch=(path,options)=>{if(options?.method==='POST' && path==='/api/jobs')newJobs++;
      if(delaying(path)){pageDelayed=true;return new Promise((resolve,reject)=>setTimeout(()=>originalFetch(path,options).then(resolve,reject),1200));}return originalFetch(path,options);};
    try{
      const opening=chat.open(id);await wait(()=>pageDelayed && !document.querySelector('#chat-loading').hidden,5000);
      document.querySelector('#prompt').value='Bozza durante apertura';await document.querySelector('#composer').onsubmit({preventDefault(){}});
      report.loadingBlocksAdmission=newJobs===0 && document.querySelector('#composer [type=submit]').disabled;
      await document.querySelector('#stop-generation').onclick();await opening;
      report.loadingCanStop=!chat.busy() && Number(list().dataset.totalMessages)===0 && !document.querySelector('#welcome').hidden;
      document.querySelector('#prompt').value='';
    }finally{MessagePort.prototype.postMessage=originalPost;window.fetch=originalFetch;}
    await chat.open(id);await frame();report.totalRecords=Number(list().dataset.totalMessages);report.maximumMounted=count();
    report.latestVisible=!!row(2047);await move(0);await wait(()=>!!row(0));report.firstAccessible=true;
    await move(scroll().scrollHeight/2);await frame();
    const visible=[...list().querySelectorAll('.message')].find(item=>item.getBoundingClientRect().bottom>scroll().getBoundingClientRect().top+10 && item.getBoundingClientRect().top<scroll().getBoundingClientRect().bottom-20);
    const index=Number(visible.dataset.messageIndex),button=visible;button.focus({preventScroll:true});
    chat.paint();await frame();report.focusPreserved=document.activeElement===button;
    await move(0);report.offscreenFocusRetained=row(index)===button && document.activeElement===button;report.maximumMounted=Math.max(report.maximumMounted,count());
    scroll().focus({preventScroll:true});await move(0);
    await move(row(0).getBoundingClientRect().bottom-scroll().getBoundingClientRect().top+scroll().scrollTop+22);await wait(()=>!!row(1));
    const thinkingOffset=scroll().scrollTop,thinking=row(1).querySelector('.reasoning');thinking.open=true;await frame();await move(scroll().scrollHeight);await frame();await move(thinkingOffset);await wait(()=>!!row(1));
    report.expansionRestored=row(1).querySelector('.reasoning').open;
    const branch=await call(`/api/chats/${id}/fork`,'POST',{expectedVersion:header.version,index:1800,mode:'edit',text:'Rispondi solo OK.'});
    await chat.open(branch.id);await frame();await move(scroll().scrollHeight/2);await frame();
    const reader=[...list().querySelectorAll('.message')].find(item=>item.getBoundingClientRect().top>=scroll().getBoundingClientRect().top && item.getBoundingClientRect().top<scroll().getBoundingClientRect().bottom);
    const readingIndex=Number(reader.dataset.messageIndex),readingTop=reader.getBoundingClientRect().top;
    const resizeAnchor=[...list().querySelectorAll('.message')].find(item=>item.getBoundingClientRect().top<=scroll().getBoundingClientRect().top && item.getBoundingClientRect().bottom>scroll().getBoundingClientRect().top)||reader;
    const resizeIndex=Number(resizeAnchor.dataset.messageIndex),resizeTop=resizeAnchor.getBoundingClientRect().top;
    const oldWidth=list().style.width;list().style.width=`${Math.max(220,list().getBoundingClientRect().width-60)}px`;await frame();await frame();
    report.resizePreservesAnchor=!!row(resizeIndex) && Math.abs(row(resizeIndex).getBoundingClientRect().top-resizeTop)<8;
    list().style.width=oldWidth;await frame();await frame();
    const readingOffset=scroll().scrollTop;
    document.querySelector('#prompt').value='Rispondi soltanto con OK, senza spiegazioni.';
    const submission=document.querySelector('#composer').onsubmit({preventDefault(){}});
    await wait(()=>scroll().scrollHeight-scroll().scrollTop-scroll().clientHeight<100,10000);await frame();
    report.sendJumpsToBottom=true;
    await move(readingOffset);await wait(()=>!!row(readingIndex));
    const streamingTop=row(readingIndex).getBoundingClientRect().top;
    report.jumpVisible=!document.querySelector('#chat-jump').hidden;
    report.beforeStreaming={readingIndex,scrollTop:scroll().scrollTop,indices:[...list().querySelectorAll('.message')].map(item=>Number(item.dataset.messageIndex))};
    await submission;await frame();
    report.afterStreaming={scrollTop:scroll().scrollTop,indices:[...list().querySelectorAll('.message')].map(item=>Number(item.dataset.messageIndex))};
    report.readerPositionDelta=row(readingIndex)?Math.abs(row(readingIndex).getBoundingClientRect().top-streamingTop):99999;
    report.streamDoesNotJump=report.readerPositionDelta<8 && scroll().scrollHeight-scroll().scrollTop-scroll().clientHeight>100;
    document.querySelector('#chat-jump').click();await frame();
    report.jumpReturnsToBottom=scroll().scrollHeight-scroll().scrollTop-scroll().clientHeight<100 && document.querySelector('#chat-jump').hidden;
    await move(scroll().scrollHeight);await wait(()=>!!row(1802));report.answerCharacters=row(1802).querySelector('.answer')?.textContent.length||0;report.newAnswer=report.answerCharacters>0 && !list().querySelector('.error');
    report.finishReason=(await call(`/api/chats/${branch.id}/rows/1802`)).messages[0].finishReason;
    report.absoluteActionIndex=Number(row(1800).dataset.actionIndex)===1800;
    await chat.open(id);await move(0);report.originalPreserved=Number(list().dataset.totalMessages)===2048 && !!row(0);
    report.maximumMounted=Math.max(report.maximumMounted,count());report.bounded=report.maximumMounted<=65;
    report.passed=['customScrollAnchor','loadingBlocksAdmission','loadingCanStop','latestVisible','firstAccessible','focusPreserved','offscreenFocusRetained','expansionRestored','resizePreservesAnchor','sendJumpsToBottom','jumpVisible','streamDoesNotJump','jumpReturnsToBottom','newAnswer','absoluteActionIndex','originalPreserved','bounded'].every(key=>report[key]);return report;
  }finally{
    tracker.disconnect();await chat.reset();if(id){await call(`/api/chats/${id}/family`,'DELETE');report.fixtureRemoved=true;}
    report.profileRestored=JSON.stringify(await call('/api/profile'))===JSON.stringify(profile);
    for(const [tool,pressed]of originalTools){const button=document.querySelector(`[data-tool="${tool}"]`);if(button && button.getAttribute('aria-pressed')!==pressed)button.click();}
  }
};
'installed';

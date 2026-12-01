// Real renderer/archive fixture; no model inference is simulated or claimed here.
window.__mathSmoke=async()=>{
 const api=await import('/api.js'),chat=await import('/chat.js'),markdown=await import('/message-markdown.js'),themes=await import('/theme.js');
 const call=(path,method='GET',body)=>api.request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
 const wait=async(fn)=>{const end=performance.now()+30000;while(!await fn()){if(performance.now()>end)throw Error('Math UI timeout');await new Promise(r=>setTimeout(r,100));}};
 await wait(()=>api.connected());if(chat.busy()||document.querySelector('#prompt')?.value.trim())throw Error('Leave user generation/draft untouched');
 const profile=await call('/api/profile'),theme=themes.themePreference(),title=`Fixture formule ${crypto.randomUUID()}`;let id;
 const report=window.__mathReport={passed:false};const violations=[],watch=event=>violations.push(event.violatedDirective);
 document.addEventListener('securitypolicyviolation',watch);
 const source=[String.raw`Una formula inline: \(\frac{1}{2}\), un'altra $x^2$.
\[
x=\frac{-b\pm\sqrt{b^2-4ac}}{2a}
\]
$$\begin{pmatrix}1&2\\3&4\end{pmatrix}$$
\(\href{javascript:alert(1)}{link}\) e \(\includegraphics{https://example.com/pixel}\).
\(\unknown{<script>alert(1)</script>}\)
\(\def\loop{\loop}\loop\)`,
 'Valute: $5 e $6; codice inline: `$x$`.', '```latex','$$x^2$$','```',
 String.raw`Molto lunga: \(`+'x+'.repeat(320)+String.raw`1\)`].join('\n');
 try{
  await chat.reset();await call('/api/profile','PATCH',{historyEnabled:true});
  const header=await call('/api/chats/archive','POST',{title});id=header.id;
  await call(`/api/chats/${id}/messages`,'POST',{expectedVersion:header.version,messages:[{type:'user',text:'Fixture del solo rendering'},{type:'assistant',text:source,complete:true,outputStarted:true,finishReason:'LENGTH'}]});
  await chat.open(id);await document.fonts.ready;
  const answer=document.querySelector('#messages .assistant .answer');
  report.version=globalThis.katex?.version;report.rendered=answer.querySelectorAll('.katex').length>=4;
  report.fraction=!!answer.querySelector('mfrac');report.matrix=!!answer.querySelector('mtable');report.mathml=!!answer.querySelector('annotation[encoding="application/x-tex"]');
  report.noHtmlOrExternalResources=answer.querySelectorAll('a,img,script,iframe').length===0;
  report.fallback=answer.querySelectorAll('.math-fallback').length>=2;
  report.codeLiteral=answer.querySelectorAll('pre .katex,code .katex').length===0&&answer.querySelector('pre code')?.textContent.includes('$$x^2$$');
  report.fonts=document.fonts.check('16px KaTeX_Main');
  const resources=performance.getEntriesByType('resource').filter(entry=>entry.name.includes('/vendor/katex/fonts/'));
  // Cached font loads may predate this fixture or fall outside the finite Resource Timing buffer.
  const fontUrls=[...document.styleSheets].flatMap(sheet=>[...sheet.cssRules].filter(rule=>rule.type===CSSRule.FONT_FACE_RULE&&rule.cssText.includes('KaTeX_')).flatMap(rule=>[...rule.style.getPropertyValue('src').matchAll(/url\(["']?([^"')]+)["']?\)/g)].map(match=>new URL(match[1],sheet.href).href)));
  report.localFonts=fontUrls.length>0&&fontUrls.every(url=>new URL(url).origin===location.origin)&&resources.every(entry=>new URL(entry.name).origin===location.origin);
  report.recordedFontLoads=resources.length;
  report.withinViewport=document.documentElement.scrollWidth<=innerWidth;
  const stored=(await call(`/api/chats/${id}/rows/0`)).messages[1];report.originalTexPreserved=stored.text===source;report.limitNotice=document.querySelector('#messages').textContent.includes('token limit')&&!answer.textContent.includes('token limit');
  await chat.open(id);report.reopened=document.querySelectorAll('#messages .katex').length>=4;
  themes.setTheme('dark');report.dark=!!document.querySelector('.katex')&&document.documentElement.dataset.theme==='dark';themes.setTheme('light');report.light=!!document.querySelector('.katex')&&document.documentElement.dataset.theme==='light';
  const partial=document.createElement('div');markdown.render(partial,'$$unfinished');report.partialLiteral=partial.querySelector('.katex')===null&&partial.textContent==='$$unfinished';markdown.render(partial,'$$x^2$$');report.closedStreaming=!!partial.querySelector('.katex');
  report.noCspViolations=violations.length===0;report.violations=violations;
  report.passed=['rendered','fraction','matrix','mathml','noHtmlOrExternalResources','fallback','codeLiteral','fonts','localFonts','withinViewport','originalTexPreserved','limitNotice','reopened','dark','light','partialLiteral','closedStreaming','noCspViolations'].every(key=>report[key]);return report;
 }finally{
  document.removeEventListener('securitypolicyviolation',watch);themes.setTheme(theme);await chat.reset();
  if(id){const header=await call(`/api/chats/${id}`);if(header.title!==title)throw Error('Refuse unrelated deletion');await call(`/api/chats/${id}/family`,'DELETE');}
  await call('/api/profile','PATCH',profile);report.profileRestored=true;
 }
};
'installed';

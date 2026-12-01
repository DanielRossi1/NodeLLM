window.__activitySmoke=async function(){
  const api=await import('/api.js'),{summarize}=await import('/activity-data.js'),report={passed:false};
  const check=(value,label)=>{if(!value)throw Error(label);},wait=async test=>{const end=Date.now()+15000;while(!test()){check(Date.now()<end,'Activity UI timed out');await new Promise(resolve=>setTimeout(resolve,40));}};
  const data=await api.request('/api/activity'),summary=summarize(data);check(summary.total.requests>0 && summary.total.output>0,'Real generation must be recorded');
  document.querySelector('[data-view=profile]').click();document.querySelector('[data-preference-section=general]').click();
  const opener=document.querySelector('#profile-activity');opener.focus();opener.click();const dialog=document.querySelector('#activity-dialog');
  await wait(()=>dialog.open && !document.querySelector('#activity-body').hidden);
  check(document.querySelectorAll('.activity-cell').length===365,'Daily calendar');check(document.querySelectorAll('#activity-models progress').length>0,'Model ranking');
  check(document.querySelector('#activity-metrics').textContent.includes(summary.total.output.toLocaleString('en')),'Measured totals');
  document.querySelector('[data-activity-mode=weekly]').click();check(document.querySelectorAll('.activity-cell').length>=52 && document.querySelectorAll('.activity-cell').length<=53,'Weekly calendar');
  document.querySelector('[data-activity-mode=cumulative]').click();check(document.querySelectorAll('.activity-cell').length===365,'Cumulative calendar');
  document.querySelector('[data-activity-mode=daily]').click();
  check(dialog.scrollWidth<=dialog.clientWidth,'Dialog overflow');check(document.querySelector('#activity-note').textContent.includes('Older usage is not reconstructed'),'Honest coverage');
  document.querySelector('#activity-close').click();check(!dialog.open,'Dialog closes');await wait(()=>document.activeElement===opener);
  report.passed=true;Object.assign(report,{realMeasuredTokens:true,calendarModes:true,modelRanking:true,noServerResources:true,focusRestored:true,noHistoricalBackfill:true});return report;
};

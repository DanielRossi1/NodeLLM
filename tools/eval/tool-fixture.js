/** Only fixture requests get deterministic generation parameters; broker/policy/events stay real. */
window.__toolFixture=(prompt,report)=>{
  const originalPost=MessagePort.prototype.postMessage,originalFetch=window.fetch;
  const adapt=body=>{
    const data=JSON.parse(body);
    if(!data.messages?.some(message=>message.content===prompt))return body;
    data.parameters={...data.parameters,temperature:0,seed:42,maximumTokens:report.fixtureMaximumTokens||64};data.tools=['python.execute'];
    report.fixtureParameters={temperature:0,seed:42,maximumTokens:data.parameters.maximumTokens,tools:data.tools};return JSON.stringify(data);
  };
  MessagePort.prototype.postMessage=function(data,...args){
    try{const item=JSON.parse(data);if(item.kind==='request' && item.method==='POST' && item.path==='/api/conversations/runs'){item.body=adapt(item.body);data=JSON.stringify(item);}}catch{}
    return originalPost.call(this,data,...args);
  };
  window.fetch=(path,options)=>{
    if(path==='/api/conversations/runs' && options?.method==='POST')options={...options,body:adapt(options.body)};
    return originalFetch(path,options);
  };
  return ()=>{MessagePort.prototype.postMessage=originalPost;window.fetch=originalFetch;};
};
'installed';

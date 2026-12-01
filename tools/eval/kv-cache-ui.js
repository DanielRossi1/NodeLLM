// Read-only editor interactions: no preset save, reload, model selection or generation.
window.__kvCacheSmoke=async()=>{
 const api=await import('/api.js');
 const call=(path,body)=>api.request(path,body?{method:'POST',body:JSON.stringify(body)}:{});
 const wait=async fn=>{const end=performance.now()+30000;while(!await fn()){if(performance.now()>end)throw Error('KV UI timeout');await new Promise(r=>setTimeout(r,100));}};
 const library=await call('/api/admin/models'),id=library.active;if(!id)throw Error('Preserve the selected model: load it before the test');
 const original=await call(`/api/admin/models/${id}/preset`);
 document.querySelector('[data-view=models]').click();await wait(()=>!!document.querySelector('#local-models .model-preset'));
 const details=document.querySelector(`.model-preset[data-model-id="${id}"]`);if(!details)throw Error('Active preset unavailable');
 details.closest('.model-library-details')?.setAttribute('open','');details.open=true;await wait(()=>!!details.querySelector('form'));const form=details.querySelector('form');
 const cache=form.querySelector('select'),context=form.querySelector(`[id$=-contextSize]`),output=form.querySelector(`[id$=-maximumTokens]`);
 if([...cache.options].map(o=>o.value).join(',')!=='F16,Q8_0,Q4_0,Q5_1,Q5_0,Q4_1,IQ4_NL,BF16,F32')throw Error('Missing cache levels');
 const previews={},requestMillis={};
 for(const mode of ['F16','Q8_0','Q4_0']){
  cache.value=mode;cache.dispatchEvent(new Event('input',{bubbles:true}));
  await wait(()=>form.querySelector('.model-memory').textContent.includes(`KV cache (${mode})`));
  const started=performance.now();previews[mode]=await call(`/api/admin/models/${id}/memory`,{contextSize:Number(context.value),kvCache:mode});requestMillis[mode]=performance.now()-started;
 }
 if(!(previews.F16.kvBytes>previews.Q8_0.kvBytes&&previews.Q8_0.kvBytes>previews.Q4_0.kvBytes))throw Error('Precision estimates are inconsistent');
 if(form.querySelector('button[type=submit]').textContent!=='Save and reload model')throw Error('Runtime changes need one explicit reload action');
 if(Number(output.max)!==Number(context.value)-1)throw Error('Output must share the context');
 cache.scrollIntoView({block:'start'});window.__kvCacheScreenshotReady=true;
 if(JSON.stringify(await call(`/api/admin/models/${id}/preset`))!==JSON.stringify(original))throw Error('Preview changed saved preset');
 return {passed:true,levels:['F16','Q8_0','Q4_0'],estimatesDecrease:true,outputSharesContext:true,saveAndReloadLabel:true,noPresetOrModelWrites:true,requestMillis,previews};
};

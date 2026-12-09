import * as memory from './model-memory.js';
import {renderFormats} from './model-kv-formats.js';
export function controls(form,id,preset,inputs,client,active,descriptor={},loadedContext=()=>null) {
  const label=document.createElement('label'),cache=document.createElement('select');
  cache.id=`preset-${id}-cache`;label.htmlFor=cache.id;label.textContent='KV cache precision';
  // Options come from the node (kv-formats) after each preview; until then only the saved format is listed.
  const initial=document.createElement('option');initial.value=preset.kvCache||'F16';initial.textContent=initial.value;cache.append(initial);
  cache.value=preset.kvCache||'F16';
  // Master opt-in: V cache precision apart from K. Empty means V uses the K precision (symmetric, the default).
  const valueLabel=document.createElement('label'),valueCache=document.createElement('select');
  valueCache.id=`preset-${id}-value-cache`;valueLabel.htmlFor=valueCache.id;valueLabel.textContent='V cache precision (advanced)';
  for(const [value,text] of [['','Same as K'],['F16','F16'],['Q8_0','Q8_0'],['Q4_0','Q4_0']]){const option=document.createElement('option');option.value=value;option.textContent=text;valueCache.append(option);}
  valueCache.value=preset.kvValueCache||'';
  if(descriptor.contextLength)inputs.contextSize.max=Math.min(1048576,descriptor.contextLength);
  const hint=document.createElement('p');hint.className='small muted';hint.textContent='Quantized caches change the cache, not the model; quality and speed can change. Below F16 tool calls can degrade on small models (llama.cpp warns about extreme KV quantization). Unsupported formats are disabled.';
  const warning=document.createElement('p');warning.className='notice';warning.setAttribute('role','status');
  const budget=document.createElement('p'),preview=document.createElement('div');preview.className='model-memory';preview.setAttribute('aria-live','polite');
  form.append(label,cache,valueLabel,valueCache,hint,warning,budget,preview);let revision=0,timer;
  const automatic=()=>!!inputs.automatic?.checked;const streaming=()=>!!inputs.streaming?.checked;const weightsInRam=()=>!!inputs.weightsInRam?.checked;
  const threadsAuto=()=>!!inputs.automaticThreads?.checked;
  const batchChanged=()=>Number(inputs.batchSize?.value??0)!==(preset.batchSize??0)||Number(inputs.microBatchSize?.value??0)!==(preset.microBatchSize??0);
  const changed=()=>automatic()!==!!preset.automatic || !automatic()&&Number(inputs.contextSize.value)!==preset.contextSize || Number(inputs.threads.value)!==preset.threads || cache.value!==(preset.kvCache||'F16') || valueCache.value!==(preset.kvValueCache||'') || streaming()!==!!preset.streaming || weightsInRam()!==!!preset.weightsInRam || threadsAuto()!==!!preset.automaticThreads || batchChanged();
  // After a successful save the saved values become the baseline, so the next save does not reload again without changes.
  const rebase=()=>{Object.assign(preset,{automatic:automatic(),streaming:streaming(),weightsInRam:weightsInRam(),contextSize:Number(inputs.contextSize.value),threads:Number(inputs.threads.value),kvCache:cache.value,kvValueCache:valueCache.value||null,automaticThreads:threadsAuto(),batchSize:Number(inputs.batchSize?.value??0),microBatchSize:Number(inputs.microBatchSize?.value??0)});update();};
  const modeLine=()=>modeText({automatic:automatic(),context:Number(inputs.contextSize.value),output:Number(inputs.maximumTokens.value),ceiling:Number(inputs.contextSize.max)||1048576,loaded:loadedContext()});
  const update=()=>{
    clearTimeout(timer);const captured=++revision,context=Number(inputs.contextSize.value),output=Number(inputs.maximumTokens.value);
    inputs.maximumTokens.max=Math.max(1,context-1);inputs.contextSize.disabled=inputs.maximumTokens.disabled=automatic();
    const mode=modeLine();budget.textContent=automatic()?`${mode} Computing the limits from free RAM…`:mode;
    preview.replaceChildren();
    if(!Number.isSafeInteger(context)||context<128||context>1048576)return;
    timer=setTimeout(async()=>{
      if(!active()||captured!==revision||!form.isConnected)return;
      try {
        const formats=client(`/api/admin/models/${id}/kv-formats`,{method:'POST',body:JSON.stringify({contextSize:context})}).then(list=>{
          if(active()&&captured===revision&&form.isConnected)warning.textContent=renderFormats(cache,list,preset.kvCache||'F16');
        }).catch(()=>{});
        const result=await client(`/api/admin/models/${id}/memory`,{method:'POST',body:JSON.stringify({contextSize:context,kvCache:cache.value,kvValueCache:valueCache.value||null,streaming:streaming()})});
        await formats;
        if(!active()||captured!==revision||!form.isConnected)return;memory.render(preview,automatic()?result.automatic?.memory||result:result);
        if(automatic()&&result.automatic)budget.textContent=`${modeLine()} ${automaticText(result.automatic)}`;
      }catch(error){if(active()&&captured===revision&&form.isConnected)preview.textContent=error.message;}
    },180);
    form.dispatchEvent(new Event('runtime-preset-change'));
  };
  for(const input of [cache,valueCache,inputs.contextSize,inputs.maximumTokens,inputs.threads,inputs.automatic,inputs.streaming,inputs.weightsInRam,inputs.automaticThreads,inputs.batchSize,inputs.microBatchSize].filter(Boolean))input.addEventListener('input',update);
  update();return {cache,valueCache,changed,rebase};
}
/** One line naming the preset mode, its ceiling or manual value, and the context of the instance loaded now (null = none). */
export function modeText({automatic,context,output,ceiling,loaded}){
  const now=Number.isSafeInteger(loaded)&&loaded>0?`Loaded now with ${loaded} tokens`:'No model loaded';
  if(automatic)return `Mode: Automatic · ceiling ${ceiling} tokens (model and engine maximum) · ${now}.`;
  return `Mode: Manual · ${context} tokens · ${now}. Output cap ${output}; up to ${Math.max(0,context-output)} remain for input, instructions and tools.`;
}
const mib=bytes=>`${Math.round(bytes/1048576)} MiB`;
/** Plain-language summary of the limits a load would get now; the engine recomputes them at each load. */
export function automaticText(limits){
  if(limits.fits===false)return 'Automatic: not enough free RAM for the smallest context. Unload the current model or choose a smaller model.';
  const reason=limits.ramLimited?`limited by ${mib(limits.freeBytes)} of free RAM`:'the model and engine maximum';
  const where=limits.streamed?'weights streamed from storage, slower':'weights fully in RAM';
  return `Automatic: context ${limits.contextSize} tokens (${reason}; ${where}), answer up to ${limits.maximumTokens} tokens including reasoning. Recomputed at each load.`;
}

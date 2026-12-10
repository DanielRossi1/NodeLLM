const bytes = value => value == null ? 'Unknown' : `${(value/2**20).toFixed(1)} MiB`;
const SERVER_VERDICTS={LIKELY_FITS:'Likely to fit in available RAM',INSUFFICIENT:'Not enough available RAM',UNKNOWN:'Cannot determine RAM fit'};
export function assessment(memory) {
  if(!memory)return {state:'UNKNOWN',label:'Cannot determine RAM fit'};
  if(memory.fit==='LOADED')return {state:'LOADED',label:'Loaded with this context and KV cache'};
  if(memory.fit==='AFTER_UNLOAD')return {state:'AFTER_UNLOAD',label:'May fit after unloading the current model'};
  if(memory.fit==='REDUCE_CONTEXT')return {state:'REDUCE_CONTEXT',label:`Fits with a smaller context (up to ${memory.maximumContextTokens} tokens)`};
  if(memory.fit==='FITS_WITH_STREAMING')return {state:'FITS_WITH_STREAMING',label:memory.placement==='MAPPED'?'Fits, mapped from storage (slower)':'Fits with storage streaming (slow)'};
  // The engine's own verdict wins whenever it is present; the rules below only serve responses without one.
  if(Object.hasOwn(SERVER_VERDICTS,memory.fit))return {state:memory.fit,label:SERVER_VERDICTS[memory.fit]};
  const required=memory.estimatedRequiredBytes ?? (Number.isFinite(memory.estimatedBaseBytes) && Number.isFinite(memory.runtimeReserveBytes)?memory.estimatedBaseBytes+memory.runtimeReserveBytes:null);
  if(memory.weightsBytes>memory.ramAvailableBytes || memory.exceedsAvailable || required!=null && required>memory.ramAvailableBytes)return {state:'INSUFFICIENT',label:'Not enough available RAM'};
  if(required==null)return {state:'UNKNOWN',label:'Cannot determine RAM fit'};
  return {state:'LIKELY_FITS',label:'Likely to fit in available RAM'};
}
export function describe(memory) {
  if (!memory) return 'Memory estimate unavailable.';
  return `Context ${memory.contextSize} tokens: weights ${bytes(memory.weightsBytes)}, KV ${memory.kvCache||'F16'} ${bytes(memory.kvBytes)}. Estimated base ${bytes(memory.estimatedBaseBytes)}; Available RAM ${bytes(memory.ramAvailableBytes)}.${memory.exceedsAvailable ? ' The theoretical base exceeds available RAM.' : ''}`;
}
export function render(root,memory) {
  root.replaceChildren();const verdict=assessment(memory),label=document.createElement('strong'),loaded=memory?.fit==='LOADED';label.className=verdict.state==='INSUFFICIENT'?'error':'';label.textContent=verdict.label;root.append(label);
  const table=document.createElement('table');table.className='memory-budget';
  for(const [title,value] of [['Context used in this calculation',memory?.contextSize?`${memory.contextSize} tokens`:'Unknown'],[memory?.placement==='MAPPED'?'GGUF weights, mapped from storage (page cache, evictable)':memory?.streamed?'Weights streamed from storage (not in RAM)':memory?.measuredWeights?'Observed model buffers':'GGUF weights (estimate)',bytes(memory?.weightsBytes)],[`KV cache (${memory?.kvCache||'F16'})`,bytes(memory?.kvBytes)],['Runtime allowance',bytes(memory?.runtimeReserveBytes)],['Estimated total',bytes(memory?.estimatedRequiredBytes)],['RAM available at this estimate',bytes(memory?.ramAvailableBytes)],...(memory?.switchReleasedBytes>0?[[`Includes freed by unloading ${memory.switchFrom||'the loaded model'}`,`~${bytes(memory.switchReleasedBytes)}`]]:memory?.ownCreditBytes>0?[['Held by this instance (counted for reload)',bytes(memory.ownCreditBytes)]]:[]),[loaded?'If reloaded now, free RAM allows':'New-load context ceiling',ceilingText(memory,loaded)]]) {
    const row=document.createElement('tr'),label=document.createElement('th'),cell=document.createElement('td');label.textContent=title;cell.textContent=value;row.append(label,cell);table.append(row);
  }
  root.append(table);
  const vision=memory?.vision;
  if(vision){const mib=value=>value==null?'unknown':`${Math.round(value/2**20)} MiB`,line=document.createElement('p');line.className='small';
    line.textContent=vision.fit==='STREAMED'?'Vision projector: images need resident weights, so the projector stays detached while weights are streamed.':
      `Vision projector adds about ${mib(vision.extraBytes)} (file ${mib(vision.projectorBytes)} + encoder ${mib(vision.encoderMarginBytes)}); with it the estimate is ${mib(vision.requiredWithProjectorBytes)} against ${mib(vision.budgetBytes)}: ${vision.fit==='LIKELY_FITS'?'fits':vision.fit==='INSUFFICIENT'?'does not fit, the model would load text-only':'cannot be determined'}. Estimate: ${vision.formula}.`;root.append(line);}
  if(memory?.estimatedRequiredBytes!=null&&memory.budgetBytes>0){const meter=document.createElement('meter');meter.min=0;meter.max=memory.budgetBytes;meter.low=meter.max*.7;meter.high=meter.max*.9;meter.optimum=0;meter.value=memory.estimatedRequiredBytes;meter.setAttribute?.('aria-label','Estimated requirement compared with available RAM');root.append(meter);}
  if(memory?.residentKvBytes>0){const allowance=document.createElement('p');allowance.className='small';allowance.textContent=`Current KV buffers: ${bytes(memory.residentKvBytes)}. Unload first to release them; weights are not counted as free RAM twice.`;root.append(allowance);}
  const note = document.createElement('p'); note.className = 'muted small'; note.textContent = (loaded ? 'The running instance is unaffected by this estimate. ' : '') + (memory?.note || (memory ? 'Estimate for the stated context and KV precision. Runtime allowance is not a peak guarantee.' : 'Unknown metadata prevents a reliable fit calculation.')); root.append(note);
}
/** Ceiling for a fresh load with the RAM free now; for the loaded instance it is a what-if, never an error. */
function ceilingText(memory,loaded){
  if(memory?.maximumContextTokens==null)return 'Unknown';
  if(memory.maximumContextTokens===0)return loaded?'Too little free RAM for a reload now':'Insufficient free RAM';
  return `${memory.maximumContextTokens} tokens`;
}

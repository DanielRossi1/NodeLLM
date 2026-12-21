import {controls} from './model-cache.js';
import * as threads from './model-threads.js';
import { presetToggle } from './checkbox-row.js';
const fields = {contextSize:['Context (tokens)',128,1048576,1],threads:['CPU threads',1,32,1],maximumTokens:['Output limit (tokens)',1,1048575,1],
  temperature:['Temperature',0,2,'any'],topP:['Top p',.01,1,'any'],topK:['Top K (0 = disabled)',0,10000,1],minP:['Min p',0,1,'any'],
  repeatPenalty:['Repeat penalty',.1,2,'any'],repeatLastN:['Last generated tokens',0,8192,1],seed:['Seed (blank = random)',0,4294967294,1],
  presencePenalty:['Presence penalty',-2,2,'any'],frequencyPenalty:['Frequency penalty',-2,2,'any'],
  dryMultiplier:['DRY multiplier (0 = off)',0,5,'any'],dryBase:['DRY base',1,4,'any'],dryAllowedLength:['DRY allowed length',1,20,1],
  dryPenaltyLastN:['DRY window (-1 = context)',-1,1048576,1]};
export function editor(root,id,client,active,isLoaded=()=>false,descriptor={},loadedContext=()=>null) {
  const details = document.createElement('details'); details.className = 'model-preset';details.dataset.modelId=id;
  const title = document.createElement('summary'); title.textContent = 'Model preset'; details.append(title); root.append(details);
  let loaded = false;
  details.ontoggle = async () => {
    if (!details.open || loaded || !active()) return; loaded = true;
    const note = document.createElement('p'); note.textContent = 'Loading preset…'; details.append(note);
    try {
      const preset = await client(`/api/admin/models/${id}/preset`); if (!active() || !details.isConnected) return;
      const form = document.createElement('form'); form.dataset.modelPreset = id;
      const grid = document.createElement('div'); grid.className = 'preset-grid'; const inputs = {}, captions = {};
      for (const [name,[label,min,max,step]] of Object.entries(fields)) {
        const row = document.createElement('div'), caption = document.createElement('label'), input = document.createElement('input');
        captions[name] = caption; input.id = `preset-${id}-${name}`; caption.htmlFor = input.id; caption.textContent = label; input.type = 'number'; input.min = min; input.max = max; input.step = step;
        input.required = name !== 'seed'; input.value = (name in preset ? preset[name] : preset.generation[name]) ?? ''; inputs[name] = input;
        row.append(caption,input); grid.append(row);
      }
      const threadsRow = presetToggle(id, 'automatic-threads', 'Automatic threads: tune CPU threads on this phone (CPU threads below is the manual value)', !!preset.automaticThreads);
      const automaticThreads = threadsRow.querySelector('input');
      inputs.automaticThreads = automaticThreads;
      const threadStatus = document.createElement('div'); threadStatus.id = `preset-${id}-threads-status`; threadStatus.className = 'preset-threads';
      const threadError = document.createElement('p'); threadError.className = 'error small'; threadError.setAttribute('role', 'alert');
      let tuning = null;
      let device = null;
      const readNode = async () => { const node = await client('/api/admin/node'); tuning = node.threadTuning ?? null; device = node.inferenceDevice?.active ?? null; };
      const retune = async () => {
        threadError.textContent = '';
        try { await client('/api/admin/model/retune', {method:'POST', body:'{}'}); await readNode(); renderThreads(); }
        catch (cause) { threadError.textContent = cause?.message || 'Re-tune failed.'; }
      };
      const renderThreads = () => threads.render(threadStatus, isLoaded() ? tuning : null, automaticThreads.checked, isLoaded() ? retune : null, isLoaded() ? device : null);
      automaticThreads.addEventListener('change', renderThreads);
      const automaticRow = presetToggle(id, 'automatic', 'Automatic context and output from free RAM', !!preset.automatic);
      const automatic = automaticRow.querySelector('input');
      inputs.automatic = automatic;
      const streamingRow = presetToggle(id, 'streaming', 'Storage streaming: read weights from storage on demand (slow; RAM holds only KV cache)', !!preset.streaming);
      const streaming = streamingRow.querySelector('input');
      inputs.streaming = streaming;const streamingNote=document.createElement('p');streamingNote.className='preset-note';streamingNote.textContent='Experimental. Dense models larger than RAM run very slowly; MoE models benefit most.';
      const advanced = document.createElement('details'), advancedTitle = document.createElement('summary'), batchGrid = document.createElement('div');
      advancedTitle.textContent = 'Advanced engine settings'; batchGrid.className = 'preset-grid'; advanced.append(advancedTitle, batchGrid);
      const weightsRow = presetToggle(id, 'weights-in-ram', 'Weights in RAM (no mmap): read every weight into app memory at load. Uses more RAM than mapped weights; takes effect at the next load. Not with storage streaming.', !!preset.weightsInRam);
      const weightsInRam = weightsRow.querySelector('input');
      weightsInRam.disabled = !!preset.streaming; inputs.weightsInRam = weightsInRam;
      advanced.append(weightsRow);
      streaming.addEventListener('change', () => { weightsInRam.disabled = streaming.checked; if (streaming.checked) weightsInRam.checked = false; });
      for (const [name, caption, value] of [['batchSize', 'Prompt batch (tokens; 0 = automatic: 512 when streaming, otherwise 256)', preset.batchSize ?? 0],
        ['microBatchSize', 'Physical micro-batch (tokens; 0 = same as prompt batch)', preset.microBatchSize ?? 0]]) {
        const row = document.createElement('div'), captionLabel = document.createElement('label'), input = document.createElement('input');
        input.id = `preset-${id}-${name}`; captionLabel.htmlFor = input.id; captionLabel.textContent = caption; input.type = 'number'; input.min = 0; input.max = 2048; input.step = 1;
        input.required = true; input.value = value; inputs[name] = input; row.append(captionLabel, input); batchGrid.append(row);
      }
      const threadWarning = document.createElement('p'); threadWarning.className = 'small'; threadWarning.setAttribute('role', 'status'); advanced.append(threadWarning);
      const warnThreads = () => {
        const cores = preset.performanceCores, manual = !automaticThreads.checked;
        const over = manual && Number.isSafeInteger(cores) && (Number(inputs.threads.value) > cores || Number(preset.batchThreads ?? 0) > cores);
        threadWarning.textContent = over ? `Manual CPU threads exceed the ${cores} performance cores. Lowest-clock cores slow generation sharply; the saved value is still used.` : '';
      };
      inputs.threads.addEventListener('input', warnThreads); automaticThreads.addEventListener('change', warnThreads); warnThreads();
      const label = document.createElement('label'), prompt = document.createElement('textarea'); prompt.id = `preset-${id}-prompt`; label.htmlFor = prompt.id;
      label.textContent = 'System instructions'; prompt.rows = 4; prompt.maxLength = 8000; prompt.value = preset.systemPrompt;
      const save = document.createElement('button'); save.type = 'submit'; save.className = 'primary'; save.textContent = 'Save preset';
      const labelContext = () => { const manual = !automatic.checked; captions.contextSize.textContent = manual ? 'Context (tokens)' : 'Manual context (tokens; used only when Automatic is off)'; captions.maximumTokens.textContent = manual ? 'Output limit (tokens)' : 'Manual output limit (tokens; used only when Automatic is off)'; };
      automatic.addEventListener('change', labelContext); labelContext();
      form.append(automaticRow,streamingRow,streamingNote,threadsRow,threadStatus,threadError,grid,advanced);const cache=controls(form,id,preset,inputs,client,active,descriptor,loadedContext);form.append(label,prompt,save);details.append(form);
      if (isLoaded()) { try { await readNode(); } catch { tuning = null; device = null; } }
      renderThreads();
      const actionLabel=()=>save.textContent=isLoaded()&&cache.changed()?'Save and reload model':'Save preset';actionLabel();form.addEventListener('runtime-preset-change',actionLabel);details.addEventListener('model-preset-refresh',actionLabel);
      note.textContent = 'Context, threads and KV cache require reloading. Output cap includes reasoning and final answer.';
      form.onsubmit = async event => {
        event.preventDefault(); save.disabled = true;
        const reload=isLoaded()&&cache.changed();
        const generation = {...Object.fromEntries(Object.keys(fields).filter(key => !['contextSize','threads'].includes(key)).map(key => [key,key === 'seed' && !inputs[key].value ? null : Number(inputs[key].value)])),
          sequenceBreakers: preset.generation?.sequenceBreakers ?? null};
        try {
          await client(`/api/admin/models/${id}/preset`,{method:'PUT',body:JSON.stringify({contextSize:Number(inputs.contextSize.value),threads:Number(inputs.threads.value),systemPrompt:prompt.value,generation,kvCache:cache.cache.value,kvValueCache:cache.valueCache.value||null,automatic:automatic.checked,streaming:streaming.checked,weightsInRam:weightsInRam.checked,automaticThreads:automaticThreads.checked,batchThreads:preset.batchThreads??0,batchSize:Number(inputs.batchSize.value),microBatchSize:Number(inputs.microBatchSize.value)})});
          if(reload)await client(`/api/admin/models/${id}/load`,{method:'POST',body:'{}'});
          cache.rebase();
          if(active())note.textContent=reload?'Preset saved. Reload requested; see the loaded model status.':'Preset saved.';
          window.dispatchEvent(new CustomEvent('nodellm:updated'));
        }
        catch(error) { if (active()) note.textContent = error.message; }
        finally { if (active() && save.isConnected) save.disabled = false; }
      };
    } catch(error) { if (active()) { note.textContent = error.message; loaded = false; } }
  };
  return details;
}

export function readOnly(root,settings,contextSize) {
  const details=document.createElement('details'), summary=document.createElement('summary'); summary.textContent='Generation parameters'; details.append(summary);
  for (const [key,value] of Object.entries({contextSize,...settings})) {
    if (!fields[key]) continue;
    const row=document.createElement('p'); row.textContent=`${fields[key][0]}: ${value == null ? 'Random' : value}`; details.append(row);
  }
  root.append(details);
}

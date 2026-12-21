const bytes=value=>Number.isFinite(value)&&value>=0?value>=2**30?`${(value/2**30).toFixed(1)} GiB`:`${Math.round(value/2**20)} MiB`:'Unavailable';
const temperature=sensor=>sensor?.available&&Number.isFinite(sensor.celsius)?`${sensor.celsius.toFixed(1)} °C`:'Unavailable';
const RESIDENCY_MODES={automatic:'Automatic',always:'Always',on_demand:'On demand'};
const SPEECH_STATES={loaded:'Loaded',pinned:'Pinned by hands-free',on_demand:'On demand',none:'No model selected'};
/** The speech model's residency for Status: state, the master's mode and the decision reason (an estimate until measured on the phone). */
export function speechResidencyText(speech){
 if(!speech?.activeId)return null;
 const reason=typeof speech.residencyDecision?.reason==='string'?speech.residencyDecision.reason:'RAM plan unavailable';
 return `${SPEECH_STATES[speech.state]??'Unknown'} · keep loaded: ${RESIDENCY_MODES[speech.residencyMode]??'Unknown'} · ${reason}`;
}
/** The selected speech-to-text model as a Memory component: null when none is selected. The figure stays labelled an estimate until measured. */
export function speechComponent(speech){
 if(!speech?.activeId)return null;
 const name=speech.activeName||speech.activeId;
 // Nothing counted now (it loads on demand): say so instead of showing a 0 MiB that reads as a broken estimate.
 if(speech.residentBytes===0&&Number.isFinite(speech.estimateBytes)&&speech.estimateBytes>0)return `${name} · Not in RAM · about ${bytes(speech.estimateBytes)} when used (estimate)`;
 const size=Number.isFinite(speech.residentBytes)&&speech.residentBytes>=0?`${bytes(speech.residentBytes)} (${speech.measured?'measured':'estimate'})`:'estimate unavailable';
 return `${name} · ${size}`;
}
/** The voice (text-to-speech) engine for Status: "Loaded" with its RAM figure (labelled), or "Unloaded" (it loads on demand); null without a selection. */
export function voiceComponent(voice){
 if(!voice?.activeId)return null;
 const name=voice.activeName||voice.activeId;
 if(voice.loaded!==true)return `${name} · Unloaded (loads on demand)`;
 const size=Number.isFinite(voice.residentBytes)&&voice.residentBytes>=0?`${bytes(voice.residentBytes)} (${voice.basis==='measured'?'measured':'estimate'})`:'memory unavailable';
 return `${name} · Loaded · ${size}`;
}
export const markup=()=>`<div class="hardware-board">
<section class="hardware-section battery-section" aria-labelledby="battery-heading"><h2 id="battery-heading">Battery</h2>
<div class="battery-reading" role="group" aria-label="Battery temperature"><svg class="battery-symbol" viewBox="0 0 32 40" aria-hidden="true"><rect x="5" y="5" width="22" height="32" rx="3"/><path d="M12 2h8"/><rect id="battery-fill" x="9" y="11" width="14" height="22" rx="1"/></svg><strong id="battery-temperature">—</strong><span id="battery-level">—</span></div></section>
<section class="hardware-section cpu-section" aria-labelledby="cpu-heading"><header class="hardware-heading"><h2 id="cpu-heading">CPU</h2><span id="cpu-count" class="muted small"></span></header>
<p class="cpu-summary"><span>App CPU</span><strong id="resource-cpu">—</strong></p><div id="cpu-grid" class="cpu-grid" role="list" aria-label="CPU cores and current clocks"></div><p id="cpu-note" class="small muted"></p><p id="cpu-threads" class="small muted"></p><p id="cpu-temperature" class="small muted"></p></section></div>
<div class="memory-board"><section class="hardware-section" aria-labelledby="memory-heading"><h2 id="memory-heading">Memory</h2><p class="resource-reading"><span>Available / total</span><strong id="resource-ram">—</strong></p><meter id="ram-meter" aria-label="Available system RAM" hidden></meter><p class="resource-reading small"><span>App resident RAM</span><strong id="resource-rss">—</strong></p><p id="resource-speech-row" class="resource-reading small" hidden><span>Speech-to-text model</span><strong id="resource-speech">—</strong></p><p id="resource-speech-residency" class="small muted" hidden></p><p id="resource-voice-row" class="resource-reading small" hidden><span>Voice (TTS)</span><strong id="resource-voice">—</strong></p></section>
<section class="hardware-section" aria-labelledby="storage-heading"><h2 id="storage-heading">Storage</h2><p class="resource-reading"><span>Free / total</span><strong id="resource-storage">—</strong></p><meter id="storage-meter" aria-label="Free storage volume" hidden></meter></section></div>
<p id="status-thermal" class="small muted"></p><details class="hardware-sensors"><summary>Other temperature sensors</summary><div id="temperature-list" class="sensor-readings"></div></details><p id="status-hardware-error" class="small muted" hidden></p>`;
const threads=(state,text)=>{const counts=state.threads||{},topology=state.cpuTopology||{},clusters=(topology.clusters||[]).map(cluster=>`${cluster.cores.length} × ${cluster.maxFrequencyKHz?`${(cluster.maxFrequencyKHz/1e6).toFixed(2)} GHz`:Number.isFinite(cluster.capacity)?`capacity ${cluster.capacity}`:'unknown clock'}`);
 text('cpu-threads',`Threads: decode ${Number.isInteger(counts.decode)?counts.decode:'not loaded'} · prompt ${Number.isInteger(counts.batch)?counts.batch:'not loaded'} · ${topology.discovered?`clusters: ${clusters.join(' + ')}`:'CPU layout not discovered (using a single-cluster fallback; thread tuning is off)'}`);};
const grids=new WeakMap();
function cores(grid,values){
 let nodes=grids.get(grid);if(!nodes){nodes=new Map();grids.set(grid,nodes);}
 const valid=values.filter(core=>Number.isInteger(core.id)&&core.id>=0),ids=valid.map(core=>core.id);
 for(const [id,node] of nodes)if(!ids.includes(id)){node.remove();nodes.delete(id);}
 for(const core of valid){
  let tile=nodes.get(core.id);
  if(!tile){tile=document.createElement('div');tile.className='core-tile';tile.setAttribute('role','listitem');
   for(const tag of ['span','strong','small'])tile.append(document.createElement(tag));nodes.set(core.id,tile);}
  const clock=Number.isFinite(core.frequencyKHz)&&core.frequencyKHz>0?`${(core.frequencyKHz/1e6).toFixed(2)} GHz`:'Unavailable';
  tile.children[0].textContent=`Core ${core.id}`;tile.children[1].textContent=core.online===false?'Offline':clock;
  tile.children[2].textContent='Clock not exposed';tile.children[2].hidden=core.online===false||clock!=='Unavailable';
  tile.dataset.unavailable=String(clock==='Unavailable'&&core.online!==false);
  tile.dataset.online=String(core.online);tile.setAttribute('aria-label',`Core ${core.id}: ${tile.children[1].textContent}`);
 }
 if(grid.dataset.ids!==ids.join(',')){grid.replaceChildren(...ids.map(id=>nodes.get(id)));grid.dataset.ids=ids.join(',');}
}
function usage(meter,free,total){
 meter.hidden=!(Number.isFinite(free)&&Number.isFinite(total)&&free>=0&&total>0&&free<=total);
 if(!meter.hidden){meter.min=0;meter.max=total;meter.value=free;meter.low=0;meter.high=0;meter.optimum=total;}
}
/** Missing elements resolve to a detached node, so a changed page layout cannot throw. */
const detached=()=>document.createElement('div');
/** Runs one section; a failure is named in the page note and never blanks the other sections. */
function section(failed,name,work){try{work();}catch(error){failed.push(name);console.error(`NodeLLM status ${name}:`,error);}}
export function render(root,state){
 const field=id=>root.querySelector(`#${id}`)??detached(),text=(id,value)=>{field(id).textContent=value;};
 const sensors=state.temperatures||[],battery=sensors.find(sensor=>sensor.id==='battery'),cpu=sensors.filter(sensor=>sensor.category==='CPU'),failed=[];
 section(failed,'battery',()=>{
  text('battery-temperature',temperature(battery));field('battery-temperature').title=battery?.reason||battery?.source||'';
  field('battery-temperature').dataset.unavailable=String(temperature(battery)==='Unavailable');
  const level=state.batteryPercent,known=Number.isFinite(level)&&level>=0&&level<=100;
  text('battery-level',known?`${Math.round(level)}% charge`:'Charge unavailable');
  const fill=field('battery-fill');fill.hidden=!known;fill.setAttribute('height',String(known?22*level/100:0));fill.setAttribute('y',String(known?33-22*level/100:33));
 });
 section(failed,'cpu',()=>{
  text('resource-cpu',Number.isFinite(state.processCpuPercent)&&state.processCpuPercent>=0?`${state.processCpuPercent.toFixed(1)}%`:'Unavailable');
  text('cpu-count',Number.isInteger(state.logicalCpus)&&state.logicalCpus>0?`${state.logicalCpus} logical cores`:'');
  cores(field('cpu-grid'),state.cpuCores||[]);text('cpu-note',state.cpuCores?.length?'':'Per-core readings are not exposed.');threads(state,text);
  const live=cpu.filter(sensor=>sensor.available&&Number.isFinite(sensor.celsius));
  const reasons=[...new Set(cpu.map(sensor=>sensor.reason).filter(Boolean))].join('; ');
  text('cpu-temperature',`CPU temperature: ${!live.length?`Unavailable${reasons?` — ${reasons}`:''}`:live.length>3?`${Math.min(...live.map(sensor=>sensor.celsius)).toFixed(1)}–${Math.max(...live.map(sensor=>sensor.celsius)).toFixed(1)} °C (${live.length} sensors)`:live.map(temperature).join(' / ')}`);
  field('cpu-temperature').title=live.length?[...new Set(live.map(sensor=>sensor.source).filter(Boolean))].join('; '):cpu.map(sensor=>sensor.source||'').filter(Boolean).join('; ');
 });
 section(failed,'memory',()=>{
  text('resource-ram',`${bytes(state.ramAvailableBytes)} / ${bytes(state.ramTotalBytes)}`);text('resource-rss',bytes(state.processRssBytes));
  text('resource-storage',state.storageTotalBytes>0?`${bytes(state.storageFreeBytes)} / ${bytes(state.storageTotalBytes)}`:bytes(state.storageFreeBytes));
  usage(field('ram-meter'),state.ramAvailableBytes,state.ramTotalBytes);usage(field('storage-meter'),state.storageFreeBytes,state.storageTotalBytes);
  const speech=speechComponent(state.speechModel),row=field('resource-speech-row');row.hidden=speech==null;text('resource-speech',speech??'');
  const residency=speechResidencyText(state.speechModel),note=field('resource-speech-residency');note.hidden=residency==null;text('resource-speech-residency',residency??'');
  const voice=voiceComponent(state.voiceModel),voiceRow=field('resource-voice-row');voiceRow.hidden=voice==null;text('resource-voice',voice??'');
 });
 section(failed,'sensors',()=>{
  const list=field('temperature-list');list.replaceChildren();
  for(const sensor of sensors.filter(sensor=>sensor!==battery&&!cpu.includes(sensor))){
   const row=document.createElement('div');row.className='sensor-reading';const label=document.createElement('span'),value=document.createElement('strong');
   label.textContent=sensor.name;value.textContent=temperature(sensor);row.title=sensor.reason||sensor.source||'';row.append(label,value);list.append(row);
  }
 });
 section(failed,'thermal',()=>text('status-thermal',`Device thermal state: ${['Normal','Light','Moderate','Severe','Critical','Emergency','Shutdown'][state.thermalStatus]||'Unavailable'}`));
 const note=field('status-hardware-error');note.hidden=!failed.length;note.textContent=failed.length?`Unavailable sections: ${failed.join(', ')}.`:'';
}

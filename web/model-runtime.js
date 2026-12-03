const bytes=value=>value==null?'Not allocated':`${(value/2**20).toFixed(1)} MiB`;
const views=new WeakMap();
/** How the last load keeps its weights, as the native loader chose it (RESIDENT, PLAIN_MMAP, BLOCK_STREAM or EXPERT_MAP). */
function weightLoad(load,active){
  if(!load.loadMode)return active?'Not reported':'No model loaded';
  if(load.loadMode==='RESIDENT')return 'Resident in RAM';
  const parts=[load.loadMode.replace(/_/g,' ').toLowerCase(),`budget ${bytes(load.budgetBytes)}`];
  if(load.residentBytes>0)parts.push(`resident ${bytes(load.residentBytes)}`);
  if(load.mappedExpertBytes>0)parts.push(`experts mapped ${bytes(load.mappedExpertBytes)}`);
  return parts.join(', ');
}
/** Parallel lanes of the loaded model (docs/continuous-batching.md): lanes, their size and the aggregate sampled tokens/s. */
function parallelLanes(snapshot){
  if(!snapshot.parallelClients)return snapshot.parallelReason||'Off: one request at a time';
  const rate=snapshot.parallelSteps>0?`, ${Number(snapshot.parallelTokensPerSecond).toFixed(1)} tokens/s over the last steps (all lanes)`:'';
  return `${snapshot.parallelClients} client lanes of ${snapshot.parallelSlotContext} tokens + the phone's lane, ${snapshot.parallelBusyLanes} busy${rate}`;
}
export function render(root,data) {
  const snapshot=data.engineMemory||{},held=data.active?Number(data.memory?.[data.active]?.ownCreditBytes)||0:0;
  // Regression (23 November, phone): the held credit is shown here too, from the same payload as the Models estimate.
  const load=data.weightLoad||{};const stamp=JSON.stringify([snapshot,data.appPssBytes,data.ramAvailableBytes,held,load]);
  if(root.dataset.stamp===stamp)return;root.dataset.stamp=stamp;
  let view=views.get(root);
  if(!view){
    const details=document.createElement('details'),summary=document.createElement('summary');summary.textContent='Engine memory';details.append(summary);
    const table=document.createElement('table');table.className='memory-budget';const note=document.createElement('p');note.className='muted small';
    details.append(table,note);root.append(details);view={table,note,cells:new Map()};views.set(root,view);
  }
  for(const [title,value] of [['Model buffers',bytes(snapshot.weightsBufferBytes)],['KV buffers',bytes(snapshot.kvBufferBytes)],['Compute buffers',bytes(snapshot.computeBufferBytes)],['App resident share (PSS)',bytes(data.appPssBytes)],['RAM available at last status refresh',bytes(data.ramAvailableBytes)],['Loaded context',snapshot.contextSize?`${snapshot.contextSize} tokens`:'Unknown'],['Loaded KV precision',snapshot.kvCache||'Unknown'],['Weight load',weightLoad(load,data.active)],['Parallel requests',parallelLanes(snapshot)],['Held by this instance (counted for reload)',held>0?bytes(held):(data.active?'None reported':'No model loaded')]]) {
    let cell=view.cells.get(title);
    if(!cell){const row=document.createElement('tr'),label=document.createElement('th');cell=document.createElement('td');label.textContent=title;row.append(label,cell);view.table.append(row);view.cells.set(title,cell);}
    if(cell.textContent!==value)cell.textContent=value;
  }
  view.note.textContent='Engine buffers are allocations, not resident RAM. PSS includes the app and shared pages; do not add it to buffer sizes. KV reserves context for both input and output.'+(!snapshot.cacheInitialized?' F16 cache is allocated on the first request.':'');
}

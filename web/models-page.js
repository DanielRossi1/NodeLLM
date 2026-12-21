import * as api from './api.js';
import { pollTimer } from './poll-backoff.js';
import * as native from './native.js';
import * as presets from './model-preset.js';
import * as variantsUI from './model-variants.js';
import * as memory from './model-memory.js';
import * as runtimeMemory from './model-runtime.js';
import * as libraryUI from './model-library.js';
import * as fit from './model-fit.js';
import * as threads from './model-threads.js';
import { create as downloadView, blocksNewDownload } from './model-download.js';
import { hubSession, rememberSearch, rememberVariants } from './model-hub-session.js';
import { revealResults } from './search-reveal.js';
import { filterCount } from './model-kind.js';
import * as ttsUI from './model-tts.js';
const {element}=libraryUI;
const inputs = {text:'Text',images:'Images',audio:'Audio',video:'Video'};
// Source names are the enum names of nodellm.core.ToolProtocolSource, as serialized in /api/capabilities.
const toolSources = {VERIFIED_TEMPLATE:'verified template hash',TEMPLATE_HEURISTIC:'heuristic from template markers',NODE_GENERIC:'node generic format'};
const toolSourceLabel = source => toolSources[source] || 'source not reported';
export function bind() {
  let active = true, library, searchVersion = 0, refreshRevision = 0, libraryStamp = '', capabilityStamp = '', ttsStamp = '', variantCards = [], working = false, kindFilter = 'all';
  const client = api.sessionClient(), master = native.available();
  const field = id => document.querySelector(`#${id}`);
  const status = message => { if (active) field('model-search-status').textContent = message; };
  // Download actions rethrow so the card shows a failed Pause, Resume or Cancel next to the progress it describes.
  const download = downloadView(field('model-download'), path => send(path, {}, 'POST', {rethrow: true}), () => active, () => library?.models ?? []);
  async function send(path,body = {},method = 'POST',{rethrow = false} = {}) {
    try { if(active)field('model-action-status').textContent='';const result = await client(path,{method,body:method === 'DELETE' ? undefined : JSON.stringify(body)}); if (active && path.startsWith('/api/admin/models/download') && result?.state) download(result); if (active) await refresh(); return result; }
    catch (error) { if (rethrow) throw error; if(active)field('model-action-status').textContent=error.message; return null; }
  }
  const action = (label,callback) => { const button = element('button',label,'secondary'); button.onclick = async () => { button.disabled = true; try { await callback(); } finally { if (active && button.isConnected) button.disabled = false; } }; return button; };
  function capabilities(model,imageModel) {
    field('catalog-model').textContent = model?.descriptor?.name || model?.id || imageModel?.name || 'No model loaded';
    field('catalog-state').textContent = model ? 'Ready for requests' : imageModel ? 'Image model loaded. Open Chat to generate images.' : master ? 'Load a model from the library.' : 'The master must load a model.';
    const list = field('model-capabilities'); list.replaceChildren();
    if (!model) { if (imageModel) list.append(element('p',`Image model · ${String(imageModel.family||'sd').toUpperCase()} · text-to-image`,'model-overview')); return; }
    const descriptor = model.descriptor;
    list.append(element('p',[descriptor?.quantization,model.contextSize?`${model.contextSize.toLocaleString('en-US')} token context`:null].filter(Boolean).join(' · '),'model-overview'));
    if(master) {
      const buttons=element('div',null,'page-actions');
      const settings=action('Model settings',()=>libraryUI.openPreset(field('local-models'),library));settings.disabled=working;
      const release=action('Unload from memory',()=>send('/api/admin/models/unload'));release.disabled=working;buttons.append(settings,release);list.append(buttons);
    }
    const details=element('details',null,'model-disclosure');details.append(element('summary','Model details'));
    const tags=element('div',null,'capability-tags');
    for(const input of descriptor?.declaredInputs || (model.text?['text']:[]))tags.append(element('span',inputs[input]||input));
    details.append(tags);
    if(descriptor)details.append(element('p',`${descriptor.architecture||'Architecture not declared'} · GGUF metadata`,'muted small'));
    if(model.tools)details.append(element('p',`Tool calls: ${model.toolProtocol} · ${toolSourceLabel(model.toolDetection?.source)}`,'muted small'));
    else details.append(element('p','Tool calls: not available for this model','muted small'));
    if(model.toolDetection?.note)details.append(element('p',model.toolDetection.note,'muted small'));
    if(model.thinkingSupported)details.append(element('p','Reasoning: the chat template supports thinking','muted small'));
    if(model.fixedSystemPrompt)details.append(element('p','The model uses fixed instructions: system prompt, personal instructions and skills do not apply','muted small'));
    const vision=library?.vision?.[library.active];
    list.append(element('p',vision?.state==='ATTACHED'?'Vision: image input is on (projector attached, self-test passed).':`Vision: image input is off${vision?.reason?` (${vision.reason})`:vision?.state==='ASSOCIATED'?' (projector associated; it attaches at the next load)':' (no projector associated)'}.`,'muted small model-vision-state'));
    if(!master&&model.defaultGeneration)presets.readOnly(details,model.defaultGeneration,model.contextSize);
    if(master){const measured=element('div');measured.id='runtime-memory';details.append(measured);const tuning=element('div');tuning.id='runtime-threads';list.append(tuning);}
    list.append(details);
  }
  // A download record that is in flight, paused or failed blocks starting another one from the file list (the backend refuses it).
  const downloadActive = () => blocksNewDownload(library?.download?.state);
  function localModels() {
    libraryUI.render(field('local-models'),library,{action,send,working,client,active:()=>active,kindFilter});
    ttsSection(true);
  }
  const ttsKey = () => JSON.stringify([ttsUI.structureStamp(library.tts), working, kindFilter]);
  // The voice section has its own stamp: download progress is patched in place, and a rebuild waits while a control inside has focus (a slider drag, an open select).
  function ttsSection(force = false) {
    const count = kind => filterCount(library.models, kind, library.tts?.packages);
    const voices = field('tts-models'), showVoices = library.tts && (kindFilter === 'all' || kindFilter === 'tts');
    voices.hidden = !showVoices;
    if (showVoices) {
      const key = ttsKey();
      if (force || key !== ttsStamp) {
        if (!force && voices.contains(document.activeElement)) return;
        ttsStamp = key; ttsUI.render(voices, library.tts, {send: (path, body, method, options) => send(path, body, method, options), working});
      } else ttsUI.updateProgress(voices, library.tts.download);
    }
    const labels = {all: 'All', text: 'Text', image: 'Image generation', speech: 'Speech', tts: 'Text to speech'};
    document.querySelectorAll('[data-kind-filter]').forEach(button => { const kind = button.dataset.kindFilter; button.textContent = `${labels[kind] || kind} (${count(kind)})`; });
  }
  // Results restored from the session are shown without another catalog request and without moving the page.
  function repositories(list) {
    const node = field('model-search-results'); node.replaceChildren();
    for (const repo of list) { const row = element('div',null,'hub-repository'); row.append(element('h3',repo.id),action('View files',() => variants(repo.id))); node.append(row); }
  }
  async function variants(repo, cached = null) {
    const captured = ++searchVersion; status('Loading variants…'); field('model-variants').replaceChildren();
    try {
      if (!library) library = await client('/api/admin/models');
      if (!active || captured !== searchVersion) return;
      const result = cached ?? await client('/api/admin/models/variants',{method:'POST',body:JSON.stringify({repository:repo})}); if (!active || captured !== searchVersion) return;
      if (!cached) rememberVariants(repo, result);
      const list = field('model-variants'), heading = element('h3',repo); heading.tabIndex = -1; list.append(heading);
      const valid=()=>active&&captured===searchVersion,schedule=fit.estimates(valid);
      variantCards = [];
      for (const file of result.files) variantCards.push(variantsUI.append(list,file,repo,result.revision,library,client,() => active && captured === searchVersion,
        async body => { if (!valid()) return; const accepted = await send('/api/admin/models/download',body,'POST',{rethrow:true}); if (accepted && active) { if (active) libraryUI.notice(field('model-search-status'),'Download started. Progress is shown above the results.'); field('model-download').scrollIntoView({block:'nearest'}); } },schedule,result,downloadActive));
      status(result.files.length ? result.limited ? 'The catalog is limited to the first page of the repository.' : '' : 'No GGUF variants available.');
      if (!cached) { heading.focus({preventScroll:true}); list.scrollIntoView({block:'start'}); }
    } catch (error) { if (captured === searchVersion) status(error.message); }
  }
  if (master) {
    field('model-find').onclick=()=>{field('model-query').focus();field('model-query').scrollIntoView({block:'center'});};
    field('model-import').onclick = () => send('/api/admin/model/pick');
    const remembered = hubSession();
    if (remembered.query) field('model-query').value = remembered.query;
    if (remembered.repositories) { repositories(remembered.repositories); status(remembered.repositories.length ? '' : 'No GGUF repositories found.'); }
    if (remembered.variants) variants(remembered.repo, remembered.variants);
    field('model-search').onsubmit = async event => {
      event.preventDefault(); field('model-query').blur(); download.dismissCompleted(); const captured = ++searchVersion, query = field('model-query').value.trim(); status('Searching…'); field('model-variants').replaceChildren();
      try {
        const result = await client('/api/admin/models/search',{method:'POST',body:JSON.stringify({query})}); if (!active || captured !== searchVersion) return;
        rememberSearch(query, result.repositories); repositories(result.repositories);
        status(result.repositories.length ? '' : 'No GGUF repositories found.');
        revealResults({ input: field('model-query'), results: field('model-search-status') });
      } catch (error) { if (captured === searchVersion) status(error.message); }
    };
  }
  const poll = pollTimer(() => refresh());
  async function refresh() {
    poll.clear(); if (!active || !api.connected()) { field('catalog-state').textContent = 'Sign in to view the model.'; return; }
    // Overlapping refreshes: only the newest reply is applied, so an older answer that arrives late cannot undo a newer state.
    const current = ++refreshRevision;
    try {
      const [caps,data,node] = await Promise.all([client('/api/capabilities'),master ? client('/api/admin/models') : Promise.resolve(null),master ? client('/api/admin/node') : Promise.resolve(null)]); if (!active || current !== refreshRevision) return;
      working = data && ['LOADING','IMPORTING'].includes(data.task?.state);
      const capsStamp = JSON.stringify([caps.models,caps.imageModel,working,library?.vision?.[library.active]?.state]); if (capsStamp !== capabilityStamp) { capabilityStamp = capsStamp; capabilities(caps.models[0],caps.imageModel); }
      if (data) { library = data; const stamp = JSON.stringify([data.models,data.active,data.speech,working,data.task,data.notLoadable,data.orphans?.bytes,data.vision,data.download?.state]); if (stamp !== libraryStamp) { libraryStamp = stamp; localModels(); } else ttsSection(); document.querySelectorAll('[data-memory-id]').forEach(row => memory.render(row,data.memory[row.dataset.memoryId])); document.querySelectorAll('[data-library-model]').forEach(row=>fit.apply(row,data.memory[row.dataset.libraryModel],{loaded:row.dataset.libraryModel===data.active,blocked:!!data.notLoadable?.[row.dataset.libraryModel]})); download(data.download); variantCards.forEach(card => card.sync()); field('model-import').disabled = working; if (working) field('catalog-state').textContent = data.task.message; else if (data.loadNotice) field('catalog-state').textContent = data.loadNotice; }
      const measured=field('runtime-memory');if(data&&measured)runtimeMemory.render(measured,data);
      const tuningRow=field('runtime-threads');if(node&&tuningRow)threads.render(tuningRow,node.threadTuning,node.threadsAutomatic,()=>send('/api/admin/model/retune',{}),node.inferenceDevice?.active);
    } catch (error) { if (active && current === refreshRevision) field('catalog-state').textContent = error.message; }
    if (active && current === refreshRevision) poll.arm(2000);
  }
  document.querySelectorAll('[data-kind-filter]').forEach(button => { button.onclick = () => { kindFilter = button.dataset.kindFilter; document.querySelectorAll('[data-kind-filter]').forEach(other => other.setAttribute('aria-pressed', String(other === button))); if (library) localModels(); }; });
  const changed = () => refresh(); window.addEventListener('nodellm:updated',changed); refresh();
  return () => { active = false; searchVersion++; poll.dispose(); window.removeEventListener('nodellm:updated',changed); };
}

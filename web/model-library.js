import { editor } from './model-preset.js';
import * as context from './model-context.js';
import * as vision from './model-vision.js';
import { confirmAction } from './confirm-dialog.js';
import { modelKind, inFilter, speechLanguage } from './model-kind.js';
import { speechBreakdown } from './model-speech.js';
export const bytes = value => value >= 2**30 ? `${(value/2**30).toFixed(2)} GiB` : `${(value/2**20).toFixed(1)} MiB`;
/** A one-off notice that clears itself unless something newer replaced it; the progress bar stays the source of truth. */
export const notice = (node,message,ms=4000) => { node.textContent=message; setTimeout(()=>{ if (node.textContent===message) node.textContent=''; },ms); };
export const element = (tag,text,className) => { const node=document.createElement(tag);if(text!=null)node.textContent=String(text);if(className)node.className=className;return node; };
const inputs={text:'Text',images:'Images',audio:'Audio',video:'Video'};
// Per list: the latest library and, per model, the preset editor and expandable sections that survive a re-render.
const lists=new WeakMap();
export function render(root,library,{action,send,working,client,active,kindFilter='all'}) {
  const previous=lists.get(root)?.rows||new Map(),state={library,rows:new Map()};lists.set(root,state);
  const focused=root.contains?.(document.activeElement)?document.activeElement:null,caret=focused&&[focused.selectionStart,focused.selectionEnd];
  root.replaceChildren();
  if(!library.models.length&&kindFilter!=='tts')root.append(element('p','No models in the library.','muted'));
  const models=[...library.models].sort((a,b)=>Number(b.id===library.active)-Number(a.id===library.active));
  let shown=0;
  for(const model of models) {
    const imageModel=!!model.descriptor.imageFamily;
    if(!inFilter(model,kindFilter))continue;
    shown++;
    if(model.descriptor.architecture==='clip'){root.append(vision.projectorRow(model,library,{action,send,working}));continue;}
    if(modelKind(model)==='speech'){root.append(speechRow(model,library,{action,send,working}));continue;}
    const loaded=model.id===library.active,isImage=!!model.descriptor.imageFamily,card=element('section',null,'model-library-row');card.dataset.libraryModel=model.id;if(isImage)card.dataset.imageModel='true';
    const details=element('details',null,'model-library-details'),summary=element('summary');
    const name=element('span',model.displayName,'model-name'),meta=element('span',isImage?`Image model · ${bytes(model.bytes)} · ${model.descriptor.imageFamily.toUpperCase()}`:`${bytes(model.bytes)} · ${model.descriptor.quantization}`,'model-meta');
    const fit=element('span',loaded?'Already loaded':isImage?'':'Calculating RAM fit…','model-fit-label');fit.dataset.fitLabel='';summary.append(name,meta,fit);if(loaded)summary.append(element('span','Loaded','model-loaded'));details.append(summary);
    const body=element('div',null,'model-library-body');
    const kept=previous.get(model.id),loadedContext=()=>{const current=lists.get(root).library;return current.active===model.id?current.engineMemory?.contextSize??null:null;};
    const preset=isImage?element('p','Image model: generation settings live in the Chat template (prompt, size, steps, CFG, sampler, seed).','small muted'):(kept?.preset||editor(body,model.id,client,active,()=>lists.get(root).library.active===model.id,model.descriptor,loadedContext));
    if(kept)body.append(preset);
    const estimate=element('details',null,'model-ram-details');estimate.append(element('summary','Memory estimate'));
    const memory=element('div');memory.dataset.memoryId=model.id;estimate.append(memory);if(!isImage)body.append(estimate);
    const provenance=element('details',null,'model-source-details');provenance.append(element('summary','Source and model details'));
    provenance.append(element('p',`Declared inputs: ${model.descriptor.declaredInputs.map(input=>inputs[input]||input).join(', ')||'Not declared'}`),
      element('p',`Source: ${model.repository||'Imported from the phone'}${model.license?` · ${model.license}`:''}`),element('p',`SHA-256: ${model.sha256}`));body.append(provenance);
    const visionBox=vision.section(model,library,{action,send,working,client,active});body.append(visionBox);
    // Feedback on the row the user pressed: loading, the failure reason, or why the file cannot be a model at all.
    const blocked=library.notLoadable?.[model.id],task=library.task?.modelId===model.id?library.task:null;
    if(blocked){card.dataset.blocked='true';fit.textContent='Not a language model';card.append(element('p',blocked,'small muted model-row-note'));}
    if(task?.state==='FAILED'){const failure=element('p',task.message,'error model-row-note');failure.setAttribute('role','alert');card.append(failure);}
    // The context control next to Load/Reload: the master picks the window, the planner places the weights for it; the button sends that window.
    const loading=task?.state==='LOADING',slider=kept?.slider||context.create(model.id,client);
    slider.onChange=()=>{act.disabled=working||!!blocked||(!isImage&&slider.blocked());};
    const act=action(loading?'Loading…':loaded?'Reload':'Load',()=>{if(!isImage&&slider.blocked())return;const body=isImage?null:slider.body();return body?send(`/api/admin/models/${model.id}/load`,body):send(`/api/admin/models/${model.id}/load`);});
    act.className='primary model-load';act.disabled=working||!!blocked||(!isImage&&slider.blocked());
    act.setAttribute('aria-label',`${loaded?'Reload':'Load'} ${model.displayName}`);card.append(act);if(!blocked){slider.refresh();slider.node.dataset.libraryContext=model.id;}if(isImage)act.disabled=working||!!blocked;
    if(!loaded) {
      const remove=action('Delete model',async()=>{if(await confirmAction({title:'Delete this model?',text:'Delete this model from the phone?'}))await send(`/api/admin/models/${model.id}`,{},'DELETE');});
      remove.className='danger';remove.disabled=working;body.append(remove);
    }
    details.append(body);card.append(details);if(!blocked&&!isImage)card.append(slider.node);if(loaded&&!isImage){const note=context.measured(library);if(note)card.append(note);}root.append(card);
    const sections=[details,estimate,provenance,visionBox];kept?.sections.forEach((old,index)=>{sections[index].open=old.open;});
    state.rows.set(model.id,{preset,sections,slider});preset.dispatchEvent(new Event('model-preset-refresh'));
  }
  // Moving a kept editor detaches the field being typed in: give back focus and caret (number inputs have no caret).
  if(focused?.isConnected&&root.contains(focused)&&focused!==document.activeElement){focused.focus({preventScroll:true});try{if(caret[0]!=null)focused.setSelectionRange(caret[0],caret[1]);}catch{}}
  if(!shown&&library.models.length&&kindFilter!=='tts')root.append(element('p',kindFilter==='image'?'No image-generation models in the library.':kindFilter==='speech'?'No speech models in the library.':'No text models in the library.','muted'));
  // Weights left by an interrupted import or never registered: shown to the master with an explicit, confirmed cleanup.
  const orphans=library.orphans?.files||[];
  if(orphans.length){const row=element('section',null,'model-library-row model-orphans');
    row.append(element('p',`${orphans.length} incomplete model file${orphans.length>1?'s':''} (${bytes(library.orphans.bytes)}), left by an interrupted import. Library models are not affected.`,'small muted'));
    const clean=action('Delete incomplete files',async()=>{if(await confirmAction({title:'Delete incomplete files?',text:'Delete the incomplete model files? Models in the library are kept.'}))await send('/api/admin/models/orphans/delete',{names:orphans.map(file=>file.name)});});
    clean.className='danger';clean.disabled=working;row.append(clean);root.append(row);}
}
/** A speech-to-text model: kind, size, language capability and RAM estimate. The master chooses the one active speech model here. */
function speechRow(model,library,{action,send,working}) {
  const card=element('section',null,'model-library-row');card.dataset.libraryModel=model.id;card.dataset.speechModel='true';
  const selected=library.speech?.activeId===model.id,languages=speechLanguage(model.descriptor.speech);
  const details=element('details',null,'model-library-details'),summary=element('summary');
  const fitLine=element('span','Calculating RAM fit…','model-fit-label');fitLine.dataset.fitLabel='';
  summary.append(element('span',model.displayName,'model-name'),element('span',`Speech model · ${bytes(model.bytes)} · ${languages}`,'model-meta'),fitLine);
  if(selected)summary.append(element('span','In use for speech','model-loaded'));
  details.append(summary);
  const body=element('div',null,'model-library-body'),estimate=element('details',null,'model-ram-details');
  estimate.append(element('summary','Memory estimate'),speechBreakdown(library.memory?.[model.id]));body.append(estimate);
  body.append(element('p',`Source: ${model.repository||'Imported from the phone'}${model.license?` · ${model.license}`:''} · Weights: ${model.descriptor.quantization}`,'small muted'));
  details.append(body);card.append(details);
  // Chat's dictation capability depends on this selection: tell the rest of the page once the node accepted it.
  const select=async id=>{if(await send('/api/admin/models/speech',{id},'PUT')===null)return;window.dispatchEvent(new CustomEvent('nodellm:updated'));};
  const choose=selected?action('Stop using for speech',()=>select(null)):action('Use for speech',()=>select(model.id));
  choose.className='primary';choose.disabled=working;card.append(choose);
  const remove=action('Delete model',async()=>{if(await confirmAction({title:'Delete this model?',text:'Delete this model from the phone?'}))await send(`/api/admin/models/${model.id}`,{},'DELETE');});
  remove.className='danger';remove.disabled=working;card.append(remove);
  return card;
}
export function openPreset(root,library) {
  const id=library?.active;
  const card=[...root.querySelectorAll('[data-library-model]')].find(row=>row.dataset.libraryModel===id);
  if(!card)return;
  card.querySelector('.model-library-details').open=true;card.querySelector('.model-preset').open=true;
  const summary=card.querySelector('.model-preset>summary');summary.focus();summary.scrollIntoView({block:'start'});
}

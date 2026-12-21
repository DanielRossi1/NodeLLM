import {render as memory} from './model-memory.js';
import {apply as fit} from './model-fit.js';
import {bytes,element} from './model-library.js';
import {speechBreakdown} from './model-speech.js';
import {speechLanguage} from './model-kind.js';
let informationId = 0;
const projectorInfo = projector => { const mib = value => `${Math.round(value / 2 ** 20)} MiB`, node = element('p',`Adds about ${mib(projector.extraBytes)} of RAM when attached: file ${mib(projector.projectorBytes)} + encoder margin ${mib(projector.encoderMarginBytes)} at ${projector.imageTokenCap} image tokens (estimate). Output width ${projector.projectionDim ?? 'unknown'}.`,'small');return node; };
export function append(root,file,repository,revision,library,client,active,start,schedule=task=>task(),metadata={},busy=()=>false) {
  const card=element('section',null,'hub-variant');if(file.kind==='stt')card.dataset.speechModel='true';card.append(element('h4',file.path),element('p',bytes(file.bytes),'muted'));
  const verdict=element('p',null,'model-fit-label');verdict.dataset.fitLabel='';verdict.setAttribute('role','status');card.append(verdict);
  const details=element('section',null,'hub-information');details.id=`hub-information-${++informationId}`;details.hidden=true;
  details.setAttribute('aria-label',`Information about ${file.path}`);
  const description=element('div'),info=element('div'),note=element('p',null,'muted small');details.append(description,info,note);
  const buttons=element('div',null,'page-actions'),download=element('button','Download','primary'),refresh=element('button','Refresh RAM fit','secondary');
  const information=element('button','Info','secondary');information.type='button';information.setAttribute('aria-controls',details.id);information.setAttribute('aria-expanded','false');
  information.onclick=()=>{details.hidden=!details.hidden;information.setAttribute('aria-expanded',String(!details.hidden));};
  download.disabled=true;buttons.append(download,information,refresh);card.append(buttons,details);root.append(card);
  function describe(descriptor) {
    description.replaceChildren();
    for(const [label,value] of [['Repository',repository],['File',file.path],['Download size',bytes(file.bytes)],
      ['License',metadata.license||'Not declared by the repository'],['Revision',revision],['Expected SHA-256',file.sha256||'Not published'],
      ['Architecture',descriptor?.architecture||'Not yet available'],['Quantization',descriptor?.quantization||'Not yet available'],
      ['Model context',descriptor?.contextLength?`${descriptor.contextLength.toLocaleString('en')} tokens`:'Not declared'],
      ['Declared inputs',descriptor?.declaredInputs?.join(', ')||'Not yet available'],
      ...(file.kind==='stt'?[['Languages',speechLanguage(descriptor?.speech)||'Not yet available']]:[])]) {
      const row=element('p');row.append(element('strong',`${label}: `),document.createTextNode(String(value)));description.append(row);
    }
    description.append(element('p',file.kind==='stt'?'Speech model (whisper.cpp ggml weights). It is not a chat model; the master selects it under Local models.':'GGUF weights only. Declared capabilities do not guarantee runtime support: image input needs an associated projector and a passing self-test at load.','small muted'));
  }
  describe(null);
  // Regression (23 November, phone): a file above the download limit is explained inline; RAM fit is a separate verdict and never blocks.
  const oversize=file.supported&&file.bytes>library.maximumModelBytes;
  const supported=file.supported&&!oversize;
  let version=0,eligible=false,held=false;
  const sync=()=>{download.disabled=!eligible||held||busy();}, allow=value=>{eligible=value;sync();};
  async function estimate(){
    if(!supported||!active()||!card.isConnected)return;
    const captured=++version;allow(false);refresh.disabled=true;info.replaceChildren();describe(null);fit(card,null,{pending:true});
    note.textContent='Reading GGUF metadata and current available RAM…';
    try {
      const result=await client('/api/admin/models/estimate',{method:'POST',body:JSON.stringify({repository,revision,path:file.path,contextSize:library.defaultContextSize})});
      if(!active()||!card.isConnected||captured!==version)return;
      describe(result.descriptor);
      if(result.kind==='stt'){fit(card,result.memory);info.replaceChildren(speechBreakdown(result.memory));download.textContent='Download';allow(true);refresh.textContent='Refresh RAM fit';
        note.textContent='Estimate for a speech model beside the chat model. The checksum is verified after downloading.';return;}
      // Read from the GGUF header, never from the name: a vision projector is a companion download. It is not a model on its own and
      // has no RAM verdict here; it is associated with a model in the library, where the joint verdict is shown.
      if(result.projector){fit(card,null,{companion:true});info.replaceChildren(projectorInfo(result.projector));
        note.textContent='Vision projector (companion). Download it, then associate it with a compatible model under Local models. It is verified by SHA-256 and its GGUF header.';
        download.textContent='Download projector';allow(true);return;}
      if(result.notLoadable){fit(card,null,{blocked:true});note.textContent=result.notLoadable;download.textContent='Download';allow(false);return;}
      memory(info,result.memory);download.textContent='Download';allow(true);refresh.textContent='Refresh RAM fit';
      // A new model loads with the Automatic preset, so its verdict leads; the table below is the breakdown at the fixed default context.
      const automatic=result.automatic;
      if(automatic){fit(card,{...result.memory,fit:automatic.fit});verdict.textContent=`Automatic: ${verdict.textContent}`;
        note.textContent=`Automatic preset: ${automatic.contextSize.toLocaleString('en')} tokens of context, up to ${automatic.maximumTokens.toLocaleString('en')} answer tokens${automatic.streamed?', weights streamed from storage':''}${automatic.ramLimited?' (limited by free RAM)':''}. The table shows the estimate at ${result.memory.contextSize.toLocaleString('en')} tokens. Checksum is verified after downloading.`;}
      else{fit(card,result.memory);note.textContent='Estimate for a new load, including KV cache and runtime allowance. Checksum is verified after downloading.';}
    }catch(error){
      // A failed header read is retryable: the estimate reads the file again, the download is unaffected.
      if(active()&&card.isConnected&&captured===version){fit(card,null);note.textContent=`Estimate unavailable: ${error.message}`;download.textContent='Download without estimate';allow(true);refresh.textContent='Retry RAM fit';}
    }finally{if(active()&&card.isConnected&&captured===version)refresh.disabled=false;}
  }
  if(!file.supported){fit(card,null);verdict.textContent='Unavailable variant';note.textContent=file.reason||'This file cannot be verified for download.';refresh.disabled=true;allow(false);}
  else if(oversize){fit(card,null);verdict.textContent='Above the download limit';refresh.disabled=true;allow(false);
    note.textContent=`${bytes(file.bytes)} is above the download limit of ${bytes(library.maximumModelBytes)} per model. Raise "Download limit per model" in Administration, then search again.`;}
  else {fit(card,null,{pending:true});refresh.disabled=true;schedule(estimate);}
  refresh.onclick=()=>{refresh.disabled=true;schedule(estimate);};
  download.setAttribute('aria-label',`Download ${file.path}`);information.setAttribute('aria-label',`Info about ${file.path}`);
  // Regression (review): after a click the button stays disabled while a download record is active, so a second tap cannot start a second attempt.
  download.onclick=async()=>{if(download.disabled||!active())return;held=true;sync();try{await start({repository,revision,path:file.path});}catch(error){if(active()&&card.isConnected)note.textContent=`Download not started: ${error.message}`;}finally{held=false;if(active()&&download.isConnected)sync();}};
  return {refresh:estimate,sync};
}

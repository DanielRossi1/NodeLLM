import * as api from './api.js';
import {upload} from './attachment-upload.js';
import * as capability from './image-capability.js';
import {paint as paintDraft} from './attachment-view.js';
import {forget} from './attachment-image.js';
export {render} from './attachment-view.js';
let files=[],generation=0,queue=Promise.resolve(),changed=()=>{};
const MAXIMUM=8;
const busy=()=>files.some(file=>['UPLOADING','PREPARING'].includes(file.state));
const note=text=>{const element=document.querySelector('#attachment-note');if(element)element.textContent=text;};
const drop=file=>{if(file.id)forget(file.id);return file.id?file.client(`/api/attachments/${file.id}`,{method:'DELETE'}):Promise.resolve();};
export const pending=()=>files.length>0;
export function ready(){return !busy() && files.every(file=>file.state==='READY' && file.usable);}
export function take(){if(!ready())throw Error('Wait for attachments to finish preparing or remove unusable ones.');const result=files.map(({id,name,bytes,kind})=>({id,name,bytes,...(kind?{kind}:{})}));files=[];changed();return result;}
/** Local only: the previous user's drafts are dropped without a request under the old key (the node expires them). */
api.onUserReset(()=>{generation++;files=[];changed();});
export async function reset(){generation++;const previous=files;files=[];changed();await Promise.all(previous.map(file=>drop(file).catch(()=>{})));}
export function markup(){return `<button type="button" id="attach-file" class="attach-action">Attach document</button><input id="attachment-file" type="file" multiple accept=".txt,.md,.csv,.json,.pdf,.docx,.odt" hidden>
<button type="button" id="attach-image" class="attach-action" hidden>Attach image</button><input id="attachment-image" type="file" multiple accept="image/png,image/jpeg,image/webp" hidden>
<button type="button" id="take-photo" class="attach-action" hidden>Take photo</button><input id="attachment-camera" type="file" accept="image/*" capture="environment" hidden>
<p id="attachment-image-note" class="muted small">Images require a model and runtime with verified vision support.</p>`;}
const paint=()=>{const root=document.querySelector('#attachment-draft');if(root)paintDraft(root,files,file=>{const captured=generation;files=files.filter(item=>item!==file);changed();drop(file).catch(error=>{if(captured===generation)note(`Could not remove from the node: ${error.message}`);});});};
function add(selected){
  const captured=generation,client=api.sessionClient();
  for(const item of selected){
    if(files.length>=MAXIMUM){note(`You can attach up to ${MAXIMUM} files per message.`);break;}
    const file={name:item.name,bytes:item.size,state:'UPLOADING',client};files.push(file);
    queue=queue.catch(()=>{}).then(async()=>{
      const active=()=>captured===generation && files.includes(file);
      if(!active())return;
      try{const view=await upload(client,item,state=>{if(active()){Object.assign(file,state);changed();}},active);if(active())Object.assign(file,view);}
      catch(error){if(active())Object.assign(file,{state:'FAILED',reason:error.message});}
      if(active())changed();
    });
  }changed();
}
export function bind(onChange){
  const find=selector=>document.querySelector(selector),pairs=[['#attach-file','#attachment-file'],['#attach-image','#attachment-image'],['#take-photo','#attachment-camera']];
  if(pairs.some(pair=>pair.some(selector=>!find(selector))))return()=>{};
  const [documentButton,imageButton,cameraButton]=pairs.map(([button])=>find(button)),imageNote=find('#attachment-image-note');
  let mounted=true;
  changed=()=>{paint();onChange();};documentButton.disabled=true;
  for(const [button,input] of pairs.map(pair=>pair.map(find))){
    button.onclick=()=>input.click();
    input.onchange=()=>{const selected=[...input.files];input.value='';add(selected);};
  }
  const gate=async enabled=>{
    imageButton.hidden=!enabled;imageNote.hidden=enabled;
    if(!enabled){const images=files.filter(file=>file.kind==='image');if(images.length){files=files.filter(file=>!images.includes(file));changed();note('Images were removed: the loaded model does not accept images.');for(const file of images)drop(file).catch(()=>{});}cameraButton.hidden=true;return;}
    const camera=await capability.cameraAvailable();if(mounted&&capability.imageInput())cameraButton.hidden=!camera;
  };
  const unsubscribe=capability.subscribe(gate);gate(capability.imageInput());
  if(api.connected())api.sessionClient()('/api/capabilities').then(caps=>{if(!mounted)return;capability.set(caps);documentButton.disabled=!caps.documentInput;documentButton.title=caps.documentInput?'':'Attachments are unavailable on this node';gate(capability.imageInput());}).catch(error=>{if(mounted)documentButton.title=error.message;});
  changed();return()=>{mounted=false;unsubscribe();changed=()=>{};};
}

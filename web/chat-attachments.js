import * as api from './api.js';
import {upload} from './attachment-upload.js';
let files=[],generation=0,queue=Promise.resolve(),changed=()=>{};
const size=bytes=>`${(bytes/1024).toLocaleString('en',{maximumFractionDigits:1})} KiB`;
const busy=()=>files.some(file=>['UPLOADING','PREPARING'].includes(file.state));
export const pending=()=>files.length>0;
export function ready(){return !busy() && files.every(file=>file.state==='READY' && file.usable);}
export function take(){if(!ready())throw Error('Wait for attachments to finish preparing or remove unusable ones.');const result=files.map(({id,name,bytes})=>({id,name,bytes}));files=[];changed();return result;}
export async function reset(){generation++;const previous=files;files=[];changed();await Promise.all(previous.filter(file=>file.id).map(file=>file.client(`/api/attachments/${file.id}`,{method:'DELETE'}).catch(()=>{})));}
export function markup(){return '<button type="button" id="attach-file">Attach document</button><input id="attachment-file" type="file" multiple accept=".txt,.md,.csv,.json,.pdf,.docx,.odt" hidden><p class="muted small">Images require a model and runtime with verified vision support.</p>';}
function paint(){
  const root=document.querySelector('#attachment-draft');if(!root)return;root.replaceChildren();root.hidden=!files.length;
  for(const file of files){
    const row=document.createElement('div');row.className='attachment-chip';
    const info=document.createElement('span');info.textContent=`${file.name} · ${size(file.bytes)} · ${file.reason || ({UPLOADING:'Loading…',PREPARING:'Preparing…',READY:file.usable?'Ready':'Unusable',FAILED:'Error'})[file.state]}`;
    const remove=document.createElement('button');remove.type='button';remove.textContent='×';remove.setAttribute('aria-label',`Remove ${file.name}`);
    remove.onclick=async()=>{const captured=generation;files=files.filter(item=>item!==file);changed();if(file.id)await file.client(`/api/attachments/${file.id}`,{method:'DELETE'}).catch(error=>{if(captured===generation)document.querySelector('#attachment-note').textContent=`Could not remove from the node: ${error.message}`;});};
    row.append(info,remove);root.append(row);
  }
}
export function bind(onChange){
  const input=document.querySelector('#attachment-file'),button=document.querySelector('#attach-file');
  if(!input || !button)return()=>{};
  let mounted=true;
  changed=()=>{paint();onChange();};button.disabled=true;button.onclick=()=>input.click();
  if(api.connected())api.sessionClient()('/api/capabilities').then(caps=>{if(mounted){button.disabled=!caps.documentInput;button.title=caps.documentInput?'':'Attachments are unavailable on this node';}}).catch(error=>{if(mounted)button.title=error.message;});
  input.onchange=()=>{
    const selected=[...input.files];input.value='';const captured=generation,client=api.sessionClient();
    for(const item of selected){
      if(files.length>=8){document.querySelector('#attachment-note').textContent='You can attach up to 8 documents per message.';break;}
      const file={name:item.name,bytes:item.size,state:'UPLOADING',client};files.push(file);
      queue=queue.catch(()=>{}).then(async()=>{
        const active=()=>captured===generation && files.includes(file);
        if(!active())return;
        try{const view=await upload(client,item,state=>{if(active()){Object.assign(file,state);changed();}},active);if(active())Object.assign(file,view);}
        catch(error){if(active())Object.assign(file,{state:'FAILED',reason:error.message});}
        if(active())changed();
      });
    }changed();
  };
  changed();return()=>{mounted=false;changed=()=>{};};
}
export function render(root,message){
  if(!message.attachments?.length&&!message.attachmentNotes?.length)return;
  const list=document.createElement('div');list.className='message-attachments';
  for(const file of message.attachments||[]){const chip=document.createElement('span');chip.textContent=`${file.name} · ${size(file.bytes)}`;list.append(chip);}
  for(const file of message.attachmentNotes||[]){const chip=document.createElement('span');chip.textContent=`${file.name} · ${size(file.bytes)} · File not included in backup`;list.append(chip);}
  root.append(list);
}

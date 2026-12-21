import * as api from './api.js';
import {upload} from './attachment-upload.js';
import * as capability from './image-capability.js';
import {paint as paintDraft} from './attachment-view.js';
import {forget} from './attachment-image.js';
import {icons} from './composer-icons.js';
import {openDialog} from './dialog-open.js';
export {render} from './attachment-view.js';
let files=[],generation=0,queue=Promise.resolve(),changed=()=>{};
const MAXIMUM=8;
const CAMERA_UNAVAILABLE='Load a model with image input to send photos.';
const busy=()=>files.some(file=>['UPLOADING','PREPARING'].includes(file.state));
const note=text=>{const element=document.querySelector('#attachment-note');if(element)element.textContent=text;};
const drop=file=>{if(file.id)forget(file.id);return file.id?file.client(`/api/attachments/${file.id}`,{method:'DELETE'}):Promise.resolve();};
export const pending=()=>files.length>0;
export function ready(){return !busy() && files.every(file=>file.state==='READY' && file.usable);}
export function take(){if(!ready())throw Error('Wait for attachments to finish preparing or remove unusable ones.');const result=files.map(({id,name,bytes,kind})=>({id,name,bytes,...(kind?{kind}:{})}));files=[];changed();return result;}
/** Local only: the previous user's drafts are dropped without a request under the old key (the node expires them). */
api.onUserReset(()=>{generation++;files=[];changed();});
export async function reset(){generation++;const previous=files;files=[];changed();await Promise.all(previous.map(file=>drop(file).catch(()=>{})));}
// Attach chooser behind the paperclip (WhatsApp-style): one available kind opens its picker directly, several open this sheet.
// Rows exist only for kinds the node and the loaded model accept; the camera is not a row. Escape, Cancel and a tap outside close it.

/** What the paperclip does for the kinds available now: nothing, open one picker directly, or show the sheet. */
export function attachChoice(kinds) {
  if (kinds.length === 0) return {mode: 'none'};
  if (kinds.length === 1) return {mode: 'direct', kind: kinds[0]};
  return {mode: 'sheet'};
}

export const sheetMarkup = () => `<dialog id="attach-sheet" class="attach-sheet" aria-labelledby="attach-sheet-title"><div class="attach-sheet-body">
<h2 id="attach-sheet-title" class="attach-sheet-title">Attach</h2>
<div class="attach-sheet-rows"><button type="button" class="attach-sheet-row" id="attach-sheet-document" hidden>${icons.attach}<span>Document</span></button><button type="button" class="attach-sheet-row" id="attach-image" hidden>${icons.image}<span>Image</span></button></div>
<button type="button" class="link-button attach-sheet-close" id="attach-sheet-close">Cancel</button>
</div></dialog>`;

/** Wires the sheet once per mount. `rows` maps kind to its row button; `pick(kind)` opens that kind's picker. */
function bindSheet({sheet, paperclip, rows, pick}) {
  for (const [kind, row] of Object.entries(rows)) row.onclick = () => { sheet.close(); pick(kind); };
  document.querySelector('#attach-sheet-close').onclick = () => sheet.close();
  sheet.onclick = event => { if (event.target === sheet) sheet.close(); };
  sheet.onclose = () => { paperclip.setAttribute('aria-expanded', 'false'); paperclip.focus?.(); };
  return {
    open() {
      paperclip.setAttribute('aria-expanded', 'true');
      openDialog(sheet);
      Object.values(rows).find(row => !row.hidden)?.focus?.();
    },
    close() { if (sheet.open) sheet.close(); },
    isOpen: () => !!sheet.open,
  };
}
export function markup(){return `<button type="button" id="attach-file" class="composer-tool attach-action" aria-label="Attach" title="Attach" disabled>${icons.attach}</button><input id="attachment-file" type="file" multiple accept=".txt,.md,.csv,.json,.pdf,.docx,.odt" hidden>
<button type="button" id="take-photo" class="composer-tool attach-action" aria-label="Take photo" title="Take photo" hidden>${icons.camera}</button><input id="attachment-camera" type="file" accept="image/*" capture="environment" hidden>
<input id="attachment-image" type="file" multiple accept="image/png,image/jpeg,image/webp" hidden>${sheetMarkup()}`;}
/** The reason images are unavailable; it lives in the + menu next to the other capability notes. */
export function noteMarkup(){return `<p id="attachment-image-note" class="muted small">Images require a model and runtime with verified vision support.</p>`;}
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
  const find=selector=>document.querySelector(selector);
  const required=['#attach-file','#attachment-file','#take-photo','#attachment-camera','#attachment-image','#attach-sheet','#attach-sheet-document','#attach-image'];
  if(required.some(selector=>!find(selector)))return()=>{};
  const paperclip=find('#attach-file'), documentInput=find('#attachment-file'), cameraButton=find('#take-photo'), cameraInput=find('#attachment-camera'), imageInput=find('#attachment-image');
  const imageNote=find('#attachment-image-note'), sheet=find('#attach-sheet'), documentRow=find('#attach-sheet-document'), imageRow=find('#attach-image');
  let mounted=true, imageAllowed=false, documentAllowed=false, documentReason='';
  changed=()=>{paint();onChange();};
  const pick=kind=>(kind==='document'?documentInput:imageInput).click();
  const sheetControl=bindSheet({sheet,paperclip,rows:{document:documentRow,image:imageRow},pick});
  const kinds=()=>[documentAllowed&&'document',imageAllowed&&'image'].filter(Boolean);
  // The paperclip opens the only available picker, or the sheet when two kinds are available; with none it is disabled and says why.
  const paintPaperclip=()=>{
    const available=kinds(), choice=attachChoice(available);
    paperclip.disabled=choice.mode==='none';
    documentRow.hidden=!available.includes('document'); imageRow.hidden=!available.includes('image');
    const label=choice.mode==='direct'?`Attach ${choice.kind}`:'Attach';
    paperclip.setAttribute('aria-label',label);
    paperclip.title=choice.mode==='none'?(documentReason||'Attachments are unavailable'):label;
    if(choice.mode==='sheet'){paperclip.setAttribute('aria-haspopup','dialog');paperclip.setAttribute('aria-controls','attach-sheet');paperclip.setAttribute('aria-expanded',String(sheetControl.isOpen()));}
    else{paperclip.removeAttribute('aria-haspopup');paperclip.removeAttribute('aria-controls');paperclip.removeAttribute('aria-expanded');sheetControl.close();}
  };
  paperclip.onclick=()=>{const choice=attachChoice(kinds());if(choice.mode==='direct')pick(choice.kind);else if(choice.mode==='sheet')sheetControl.open();};
  // The camera stays in the island whenever the device can capture; without an image-capable model it is dimmed and explains itself instead of capturing.
  let captureAllowed=false;
  const paintCamera=()=>{cameraButton.hidden=!captureAllowed;cameraButton.setAttribute('aria-disabled',String(!imageAllowed));cameraButton.title=imageAllowed?'Take photo':CAMERA_UNAVAILABLE;};
  cameraButton.onclick=()=>{if(cameraButton.getAttribute('aria-disabled')==='true'){note(CAMERA_UNAVAILABLE);return;}cameraInput.click();};
  for(const input of [documentInput,imageInput,cameraInput])input.onchange=()=>{const selected=[...input.files];input.value='';add(selected);};
  const gate=async enabled=>{
    imageAllowed=enabled; imageNote.hidden=enabled; paintPaperclip();
    if(!enabled){const images=files.filter(file=>file.kind==='image');if(images.length){files=files.filter(file=>!images.includes(file));changed();note('Images were removed: the loaded model does not accept images.');for(const file of images)drop(file).catch(()=>{});}}
    paintCamera();
    const capture=await capability.captureAvailable();
    if(mounted){captureAllowed=capture;paintCamera();}
  };
  const unsubscribe=capability.subscribe(gate);gate(capability.imageInput());
  if(api.connected())api.sessionClient()('/api/capabilities').then(caps=>{if(!mounted)return;capability.set(caps);documentAllowed=caps.documentInput===true;documentReason=documentAllowed?'':'Attachments are unavailable on this node';gate(capability.imageInput());}).catch(error=>{if(mounted){documentReason=error.message;paintPaperclip();}});
  changed();return()=>{mounted=false;unsubscribe();sheetControl.close();changed=()=>{};};
}

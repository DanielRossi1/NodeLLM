import { onUserReset } from './api.js';
import { sync as syncComposerAction } from './composer-action.js';
// Memory-only composer state. Presets affect one explicit request, never profile or permissions.
let text='', preset=null, revision=0, input=null, cue=null;
const uuid=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const names={temperature:'Temperature',topP:'Top P',topK:'Top K',minP:'Min P',repeatPenalty:'Repeat penalty',repeatLastN:'Repeat window',seed:'Seed',maximumTokens:'Maximum output',thinkingEffort:'Thinking effort'};
const efforts={auto:'Auto',low:'Low',medium:'Medium',high:'High'};
function paint() {
  if(input && input.value!==text){input.value=text;input.style.height='auto';input.style.height=`${Math.min(input.scrollHeight,160)}px`;syncComposerAction();} // a loaded prompt turns the round button from microphone into Send
  if(!cue)return;
  cue.replaceChildren();cue.hidden=!preset;if(!preset)return;
  const details=document.createElement('details'),summary=document.createElement('summary');
  summary.textContent=`Preset for the next message: ${preset.title}`;details.append(summary);
  for(const [key,value] of Object.entries(preset.parameters)) {
    if(!Object.hasOwn(names,key))continue;
    const line=document.createElement('p');line.textContent=`${names[key]}: ${key==='thinkingEffort'?(efforts[value]||value):value}`;details.append(line);
  }
  const note=document.createElement('p');note.textContent='The chat thinking effort overrides the preset. Permissions are controlled by the node.';details.append(note);
  const remove=document.createElement('button');remove.type='button';remove.textContent='Remove preset';
  remove.onclick=()=>{preset=null;revision++;paint();input?.focus();};cue.append(details,remove);
}
export const pending=()=>!!((input?.value??text).trim()||preset);
export function clear(){text='';preset=null;revision++;paint();}
onUserReset(clear);
export function request(selected) {
  if(!preset)return {};
  if(selected.length)throw new Error('Presets with parameters are not yet available with tools. Remove the preset or turn tools off before sending.');
  return {preset:preset.id,presetVersion:preset.version};
}
export function bind() {
  input=document.querySelector('#prompt');cue=document.querySelector('#chat-preset');paint();
  const field=input,changed=()=>{text=field.value;revision++;};field.addEventListener('input',changed);
  return()=>{field.removeEventListener('input',changed);if(text!==field.value){text=field.value;revision++;}input=null;cue=null;};
}
/** Fetch only the caller's preset; late replies cannot replace a newer draft or bypass busy state. */
export async function receive(detail,{client,busy,navigate,confirmReplace}) {
  if(busy())throw new Error('Wait for the response or stop it before using a prompt.');
  if(!detail || typeof detail.text!=='string' || !detail.text.trim() || detail.text.length>8000 || detail.text.includes('\0'))throw new Error('The saved prompt is invalid.');
  const id=detail.presetId;
  if(id!==null && id!==undefined && (typeof id!=='string' || !uuid.test(id)))throw new Error('The preset is invalid.');
  const captured=revision;
  const item=id ? await client(`/api/prompts/${id}`) : null;
  if(captured!==revision)throw new Error('The draft has changed. Select the prompt again.');
  if(busy())throw new Error('Wait for the response or stop it before using a prompt.');
  if(item && (item.id!==id || typeof item.title!=='string' || !item.parameters || typeof item.parameters!=='object' || Array.isArray(item.parameters)))throw new Error('The preset is no longer available. Reopen saved prompts.');
  const itemVersion=item?.version===undefined?1:item.version;
  if(item && (!Number.isSafeInteger(itemVersion) || itemVersion<1))throw new Error('The preset version is invalid.');
  if(text.trim() && text!==detail.text && !await confirmReplace('Replace the message you have already written?'))return false;
  navigate();text=detail.text;preset=item?{id,version:itemVersion,title:item.title,parameters:{...item.parameters}}:null;revision++;paint();input?.focus();return true;
}
export function install({connected,client,busy,navigate,report,confirmReplace}) {
  const listener=event=>{
    if(!connected()){report('Sign in before using a saved prompt.');return;}
    receive(event.detail,{client:client(),busy,navigate,confirmReplace}).catch(error=>report(error.message));
  };
  window.addEventListener('nodellm:use-prompt',listener);
  window.nodellmDraftReady=true; // UI availability only; ownership and parameters are validated by the server.
  return()=>{window.removeEventListener('nodellm:use-prompt',listener);window.nodellmDraftReady=false;};
}

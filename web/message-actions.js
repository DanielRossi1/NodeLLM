import { openDialog } from './dialog-open.js';
import {splitReasoning} from './message-reasoning-split.js';
import {includeInContext,parsingState} from './chat-recovery.js';
import {isTerminal} from './request-state.js';
import {bind as hold} from './message-hold.js';
import {placeMenu} from './menu-place.js';
import {isImageRow} from './chat-kind.js';
import {isImageChatOpen} from './chat-kind-view.js';
import {onUserReset} from './api.js';
import {speech} from './speech-reader.js';
let binding=null, dropSelection=()=>{};
// Sign-out or another key: an open menu closes and forgets the message it was opened on.
onUserReset(()=>dropSelection());
export function available(message) {
  // An image chat has no edit or regenerate: those would start a text answer inside it.
  if(isImageChatOpen()) return message.complete===false?[]:isImageRow(message)?['delete']:['copy','delete'];
  if(message.type==='error' && message.runId && message.outputStarted===true && message.text?.trim())return ['copy'];
  if(message.type==='user')return ['copy','edit','delete'];
  if(message.type==='assistant' && message.complete!==false && message.outputStarted!==false)return ['copy','read','regenerate','delete'];
  if(message.type==='assistant' && message.complete===false && isTerminal(message.jobState)){
    return [...(message.outputStarted===true && includeInContext(message) && copyText(message).trim()?['copy']:[]),'delete'];
  }
  return [];
}
export function copyText(message) {
  const state=parsingState(message);return message.type==='assistant'?splitReasoning(message.text,!!message.reasoningPrefilled,state.complete,state.finishReason).answer:message.text;
}
export function update(root,message,index,busy) {
  if(!binding)return;
  const enabled=available(message).length>0 && !busy;
  root.dataset.actionIndex=index;root.dataset.actions=String(enabled);root.tabIndex=enabled?0:-1;
  root.dataset.reading=String(speech.isReading(message));
  if(enabled){root.setAttribute('aria-haspopup','dialog');root.setAttribute('aria-description','Press and hold for actions. Keyboard: Shift+F10.');}
  else {root.removeAttribute('aria-haspopup');root.removeAttribute('aria-description');}
}
/** The menu's message is still the one at its position: false after a chat switch or reset cleared the selection, or while a reply runs. */
export function selectionHolds(state,selected){return !!selected && !state.busy && state.messages[selected.index]===selected.message;}
export function bind(read,change) {
  const menu=document.querySelector('#message-menu'),edit=document.querySelector('#message-edit'),deletion=document.querySelector('#message-delete'),list=document.querySelector('#messages');
  if(!menu || !edit || !deletion)return()=>{};
  const note=document.querySelector('#message-actions-note'),input=edit.querySelector('textarea');let anchor=null,selected=null;
  const restore=()=>{if(anchor){delete anchor.dataset.actionOpen;if(anchor.isConnected)anchor.focus({preventScroll:true});else document.querySelector('#chat-scroll')?.focus({preventScroll:true});}};
  const close=()=>{for(const dialog of [menu,edit,deletion])if(dialog.open)dialog.close();restore();};
  dropSelection=()=>{close();anchor=null;selected=null;note.textContent='';};
  const apply=async(mode,text)=>{
    const state=read();
    if(!selectionHolds(state,selected))throw Error('The chat has changed. Reopen the message menu.');
    speech.cancel(); // the answer being read may be the one that changes or disappears
    await change(selected.index,mode,text);
  };
  const show=(row,x,y)=>{
    const state=read(),index=Number(row.dataset.actionIndex),message=state.messages[index];
    if(state.busy || !message || !available(message).length)return false;
    if(menu.open || edit.open || deletion.open)return true;
    anchor=row;anchor.focus({preventScroll:true});anchor.dataset.actionOpen='true';selected={index,message};note.textContent='';menu.replaceChildren();
    for(const action of available(message)) {
      const option=document.createElement('button');option.type='button';option.dataset.action=action;
      option.textContent={copy:'Copy',read:speech.isReading(message)?'Stop reading':'Read aloud',edit:'Edit and resend',regenerate:'Regenerate',delete:'Delete'}[action];
      if(action==='delete')option.className='message-delete-action';
      option.onclick=async()=>{
        menu.close();
        if(action==='edit'){input.value=message.text;openDialog(edit);input.focus();return;}
        if(action==='delete'){openDialog(deletion);deletion.querySelector('[data-delete-cancel]').focus();return;}
        try {
          if(action==='copy'){await navigator.clipboard.writeText(copyText(message));note.textContent='Copied.';}
          else if(action==='read'){if(speech.isReading(message))speech.cancel();else{const result=await speech.readAloud(copyText(message),message);note.textContent=result?.ok?result.message:'';}} // a failure is shown once, by the player
          else await apply(action);
        }catch(error){note.textContent=action==='copy'?'Copy is unavailable. Select the text to copy it.':error.message;}
        restore();
      };menu.append(option);
    }
    openDialog(menu);
    const rect=row.getBoundingClientRect(),top=Number.isFinite(y)?y:rect.top+32;
    placeMenu(menu,{left:Number.isFinite(x)?x:rect.left,top,flipTop:top});
    menu.querySelector('button')?.focus();return true;
  };
  const release=hold(list,show);
  // The row of the message being read carries the marker, wherever the list is scrolled.
  const unmark=speech.subscribe(()=>{const state=read();for(const row of list.querySelectorAll('[data-action-index]'))row.dataset.reading=String(speech.isReading(state.messages[Number(row.dataset.actionIndex)]));});
  for(const dialog of [menu,edit,deletion]) {
    dialog.oncancel=()=>restore();
    dialog.onkeydown=event=>{if(event.key==='Escape'){event.preventDefault();event.stopPropagation();close();}};
    dialog.onclick=event=>{if(event.target===dialog)close();};
  }
  edit.querySelector('[data-edit-cancel]').onclick=deletion.querySelector('[data-delete-cancel]').onclick=close;
  edit.querySelector('form').onsubmit=async event=>{
    event.preventDefault();const text=input.value.trim();if(!text)return;edit.close();
    try{await apply('edit',text);}catch(error){note.textContent=error.message;}restore();
  };
  deletion.querySelector('[data-delete-confirm]').onclick=async()=>{
    deletion.close();try{await apply('delete');}catch(error){note.textContent=error.message;}restore();
  };
  binding={menu,edit,deletion};return()=>{release();unmark();close();binding=null;dropSelection=()=>{};};
}

import { openDialog } from './dialog-open.js';
import * as api from './api.js';
/** Owned metadata only; no chat load, generation, or profile mutation. */
export function bind(changed) {
  const dialog=document.querySelector('#history-rename');if(!dialog)return {open(){},cancel(){}};
  const input=dialog.querySelector('input'),save=dialog.querySelector('[type=submit]'),status=dialog.querySelector('[data-title-status]');
  let epoch=0,selected=null,anchor=null,saving=false;
  const cancel=()=>{epoch++;selected=null;saving=false;if(dialog.open)dialog.close();if(anchor?.isConnected)anchor.focus({preventScroll:true});};
  const current=generation=>generation===epoch && dialog.open;
  api.onUserReset(cancel); // sign-out or another key: the rename of the previous user closes without a message
  async function open(item,client,button) {
    cancel();const generation=epoch;anchor=button;status.textContent='';input.value=item.title;save.disabled=true;input.disabled=true;
    openDialog(dialog);
    try {
      const actor=await client('/api/session');if(!current(generation))return;
      selected={item,client,actor};input.disabled=false;save.disabled=false;input.focus();input.select();
    }catch(error){if(current(generation))status.textContent=error.message;}
  }
  dialog.querySelector('[data-title-cancel]').onclick=cancel;
  dialog.oncancel=event=>{event.preventDefault();cancel();};
  dialog.onkeydown=event=>{if(event.key==='Escape'){event.preventDefault();event.stopPropagation();cancel();}};
  dialog.onclick=event=>{if(event.target===dialog)cancel();};
  dialog.querySelector('form').onsubmit=async event=>{
    event.preventDefault();if(saving || !selected)return;
    const title=input.value.trim();if(!title){status.textContent='Enter a title.';input.focus();return;}
    if(title.length>120 || /[\u0000-\u001f\u007f]/.test(title)){status.textContent='Use a single-line title of up to 120 characters.';return;}
    const generation=epoch,{item,client,actor}=selected;saving=true;save.disabled=true;status.textContent='';
    try {
      if(!api.connected())throw Error('Sign in again before renaming the chat.');
      const session=await client('/api/session');if(!current(generation))return;
      if(session.userId!==actor.userId || session.role!==actor.role)throw Error('The user has changed. Reopen history.');
      const result=await client(`/api/chats/${item.id}/title`,{method:'POST',body:JSON.stringify({title,expectedTitleVersion:item.titleVersion||0})});
      if(!current(generation))return;
      cancel();changed(result);
    }catch(error){if(current(generation)){status.textContent=error.status===409?'The title has changed. Close and reopen history before renaming.':error.message;input.focus();}}
    finally{if(current(generation)){saving=false;save.disabled=false;}}
  };
  return {open,cancel};
}

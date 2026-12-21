const interactive='button,a,summary,input,textarea,select,[contenteditable="true"]';
/** One primary contact, cancelled by scrolling/movement; never intercept embedded controls. */
export function bind(list,open) {
  let timer=null,contact=null,suppressUntil=0;
  // The long press also starts the phone's own text selection (handles and a Copy toolbar over the app menu); an opened menu replaces it.
  const openMenu=(anchor,x,y)=>{const opened=open(anchor,x,y);if(opened)globalThis.getSelection?.()?.removeAllRanges?.();return opened;};
  const row=target=>target?.closest?.('.message[data-actions="true"]');
  const cancel=()=>{clearTimeout(timer);timer=null;contact?.anchor?.classList?.remove('holding');contact=null;};
  const down=event=>{
    cancel();
    if(!['touch','pen'].includes(event.pointerType) || event.isPrimary===false || event.target.closest(interactive))return;
    const anchor=row(event.target);if(!anchor)return;
    contact={id:event.pointerId,x:event.clientX,y:event.clientY,anchor};anchor.classList?.add('holding');
    timer=setTimeout(()=>{
      const held=contact;cancel();if(!held?.anchor.isConnected)return;
      if(openMenu(held.anchor,held.x,held.y))suppressUntil=performance.now()+1200;
    },600);
  };
  const move=event=>{if(contact && (event.pointerId!==contact.id || Math.hypot(event.clientX-contact.x,event.clientY-contact.y)>8))cancel();};
  const context=event=>{
    if(event.target.closest(interactive))return;
    const anchor=row(event.target);if(anchor && openMenu(anchor,event.clientX,event.clientY)){event.preventDefault();cancel();}
  };
  const key=event=>{
    if(event.target.closest(interactive))return;
    if(event.key==='ContextMenu' || event.shiftKey && event.key==='F10'){
      const anchor=row(event.target);if(anchor && openMenu(anchor)){event.preventDefault();cancel();}
    }
  };
  const click=event=>{if(performance.now()<suppressUntil){event.preventDefault();event.stopImmediatePropagation();}};
  const entries=[['pointerdown',down],['pointermove',move],['pointerup',cancel],['pointercancel',cancel],['pointerleave',cancel],['contextmenu',context],['keydown',key]];
  entries.forEach(([name,handler])=>list.addEventListener(name,handler));
  list.addEventListener('click',click,true);list.addEventListener('scroll',cancel,true);
  // The scroll container is an ancestor of the list, so its event does not reach list capture.
  const scroll=list.closest('#chat-scroll');scroll?.addEventListener('scroll',cancel,{passive:true});
  return()=>{cancel();entries.forEach(([name,handler])=>list.removeEventListener(name,handler));list.removeEventListener('click',click,true);list.removeEventListener('scroll',cancel,true);scroll?.removeEventListener('scroll',cancel);};
}

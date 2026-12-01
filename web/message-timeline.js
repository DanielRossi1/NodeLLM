import {estimatedHeight,prefixHeights,locate,visibleIndices} from './message-window.js';
const sessions=new WeakMap();
const details=row=>[...row.querySelectorAll('details')].map(item=>({key:item.className,open:item.open}));
/** A bounded viewport with measured spacers; archive objects and absolute message indices stay intact. */
/** [status] receives true when the newest messages are visible, false when the reader is above them. */
export function bind(root,scroll,read,draw,status=()=>{}) {
  if(!root?.insertBefore || !scroll?.addEventListener)return null;
  let current=null,state=null,mounted=new Map(),disposed=false,scheduled=false,rendering=false,forceEnd=false;
  const identities=new WeakMap();
  const origin=()=>root.getBoundingClientRect().top-scroll.getBoundingClientRect().top+scroll.scrollTop;
  const atEnd=()=>scroll.scrollHeight-scroll.scrollTop-scroll.clientHeight<100;
  // Follow the reader's intent, not the distance to the end: a scroll up stays put until the reader returns to the bottom or sends.
  let pinned=true,lastTop=0;
  const onScroll=()=>{const top=scroll.scrollTop,gap=scroll.scrollHeight-top-scroll.clientHeight;if(gap<4)pinned=true;else if(top<lastTop-1)pinned=false;lastTop=top;schedule();};
  const schedule=()=>{if(disposed || scheduled)return;scheduled=true;requestAnimationFrame(()=>{scheduled=false;if(!disposed)render();});};
  const observer=typeof ResizeObserver==='function'?new ResizeObserver(schedule):null;
  observer?.observe(scroll);observer?.observe(root);scroll.addEventListener('scroll',onScroll,{passive:true});window.addEventListener('resize',schedule);
  function render() {
    if(disposed || rendering)return;rendering=true;
    try {
      const messages=read(),changed=messages!==current;
      if(changed) {
        mounted.forEach(row=>observer?.unobserve(row));mounted.clear();root.replaceChildren();current=messages;
        state=sessions.get(messages)||{heights:new WeakMap(),estimates:new WeakMap(),offset:0,end:true};sessions.set(messages,state);
      }
      const positions=new Map(messages.map((message,index)=>[message,index]));
      root.dataset.totalMessages=messages.length;
      const width=Math.max(100,Math.round(root.getBoundingClientRect().width));
      const gap=parseFloat(getComputedStyle(root).getPropertyValue('--message-gap'))||24;
      const height=message=>{
        const known=state.heights.get(message);if(known?.width===width && known.text===message.text)return known.height;
        const guess=state.estimates.get(message);if(guess?.width===width && guess.text===message.text)return guess.height;
        const value=estimatedHeight(message,width,gap);state.estimates.set(message,{width,text:message.text,height:value});return value;
      };
      const before=prefixHeights(messages,height),sticky=changed?state.end||forceEnd:forceEnd||pinned,resized=state.width!==undefined && state.width!==width;
      const priorAnchor=Math.min(state.anchor||0,Math.max(0,messages.length-1));
      const scrollOrigin=origin(),previousOffset=Math.max(0,scroll.scrollTop-scrollOrigin);
      const viewportTop=scroll.getBoundingClientRect().top;
      const visual=[...mounted.values()].find(row=>{const rect=row.getBoundingClientRect();return rect.top<=viewportTop && rect.bottom+gap>viewportTop;});
      const visualIndex=visual?positions.get(identities.get(visual)):undefined;
      const visualIntra=visual?Math.max(0,viewportTop-visual.getBoundingClientRect().top):0;
      const keepVisual=!changed && !resized && !sticky && visualIndex!==undefined;
      const offset=sticky?Math.max(0,before.at(-1)-scroll.clientHeight):resized?before[priorAnchor]+Math.min(state.intra||0,Math.max(0,(before[priorAnchor+1]||0)-before[priorAnchor]-1)):changed?state.offset:keepVisual?before[visualIndex]+visualIntra:previousOffset;
      const anchor=resized&&!sticky?priorAnchor:keepVisual?visualIndex:locate(before,offset),focused=document.activeElement?.closest?.('#messages > .message');
      const focusIndex=focused?positions.get(identities.get(focused))??null:null;
      const indices=visibleIndices(before,offset,scroll.clientHeight,focusIndex),needed=new Set(indices);
      // Capture viewport/anchor before removals: browsers may clamp scrollTop when rows disappear.
      const relocated=new Map();
      for(const [index,row] of mounted){const next=positions.get(identities.get(row));if(next!==undefined){row.dataset.messageIndex=next;relocated.set(next,row);}else{observer?.unobserve(row);row.remove();}}
      mounted=relocated;
      for(const [index,row] of mounted)if(!needed.has(index)){
        const known=state.heights.get(messages[index]);if(known)known.details=details(row);
        observer?.unobserve(row);row.remove();mounted.delete(index);
      }
      root.querySelectorAll('.message-spacer').forEach(item=>item.remove());
      for(const [position,index] of indices.entries()) {
        let row=mounted.get(index);const known=state.heights.get(messages[index]);
        if(row && identities.get(row)!==messages[index]){observer?.unobserve(row);row.remove();mounted.delete(index);row=null;}
        const previous=row?details(row):known?.details;
        if(!row){row=document.createElement('div');identities.set(row,messages[index]);mounted.set(index,row);observer?.observe(row);}
        row.dataset.messageIndex=index;draw(row,messages[index],index);
        if(previous)row.querySelectorAll('details').forEach(item=>{const saved=previous.find(value=>value.key===item.className);if(saved)item.open=saved.open;});
        const next=root.children[position]||null;if(next!==row)root.insertBefore(row,next);
      }
      const spacer=(pixels,beforeRow=null)=>{
        if(pixels<=0)return;const node=document.createElement('div');node.className='message-spacer';node.setAttribute('aria-hidden','true');node.style.height=`${pixels}px`;
        root.insertBefore(node,beforeRow);
      };
      let cursor=0;
      for(const index of indices){spacer(before[index]-before[cursor],mounted.get(index));cursor=index+1;}
      spacer(before.at(-1)-before[cursor]);
      mounted.forEach((row,index)=>state.heights.set(messages[index],{width,text:messages[index].text,height:row.hidden?0:row.getBoundingClientRect().height+gap,details:details(row)}));
      const after=prefixHeights(messages,height);cursor=0;
      root.querySelectorAll('.message-spacer').forEach(item=>item.remove());
      for(const index of indices){spacer(after[index]-after[cursor],mounted.get(index));cursor=index+1;}
      spacer(after.at(-1)-after[cursor]);
      const intra=Math.min(Math.max(0,offset-before[anchor]),Math.max(0,(after[anchor+1]||0)-after[anchor]-1));
      // Removing spacers can temporarily clamp scrollTop: restore from the captured logical anchor.
      const desired=sticky?Math.max(0,scroll.scrollHeight-scroll.clientHeight):scrollOrigin+after[anchor]+intra;
      if(Math.abs(scroll.scrollTop-desired)>.5)scroll.scrollTop=desired;
      lastTop=scroll.scrollTop;if(sticky)pinned=true;
      state.offset=Math.max(0,scroll.scrollTop-origin());state.end=sticky;state.width=width;
      state.anchor=locate(after,state.offset);state.intra=state.offset-after[state.anchor];
      forceEnd=false;status(atEnd());
    }finally{rendering=false;}
  }
  /** Jump to the newest message on the next frame (sending, or the reader asked for it). */
  const follow=()=>{forceEnd=true;schedule();};
  return {render,follow,dispose(){disposed=true;observer?.disconnect();scroll.removeEventListener('scroll',onScroll);window.removeEventListener('resize',schedule);}};
}

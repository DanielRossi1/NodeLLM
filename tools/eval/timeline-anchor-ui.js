window.__timelineAnchorSmoke=async()=>{
  const {bind}=await import('/message-timeline.js');
  const scroll=document.createElement('div'),root=document.createElement('div'),previousFocus=document.activeElement;
  root.id='messages'; // Isolated viewport; closest() must recognize its focused rows too.
  Object.assign(scroll.style,{position:'absolute',left:'-10000px',width:'360px',height:'400px',overflow:'auto',overflowAnchor:'none'});
  Object.assign(root.style,{display:'flex',flexDirection:'column'});root.style.setProperty('--message-gap','24px');scroll.append(root);document.body.append(scroll);
  const messages=Array.from({length:240},(_,index)=>({type:'user',text:`Anchor fixture ${index}`,id:index}));
  const frame=()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
  const view=bind(root,scroll,()=>messages,(row,message,index)=>{row.className='message';row.textContent=message.text;row.dataset.messageIndex=index;Object.assign(row.style,{height:'50px',minHeight:'50px',marginBottom:'24px'});});
  try{
    view.render();scroll.scrollTop=scroll.scrollHeight/2;scroll.dispatchEvent(new Event('scroll'));await frame();
    const anchor=[...root.querySelectorAll('.message')].find(row=>row.getBoundingClientRect().top<=scroll.getBoundingClientRect().top && row.getBoundingClientRect().bottom+24>scroll.getBoundingClientRect().top);
    const message=messages[Number(anchor.dataset.messageIndex)],top=anchor.getBoundingClientRect().top;
    const position=()=>[...root.querySelectorAll('.message')].find(row=>messages[Number(row.dataset.messageIndex)]===message);
    messages[0].text+='\nLong estimate'.repeat(200);view.render();await frame();
    const heightUpdate=!!position() && Math.abs(position().getBoundingClientRect().top-top)<2;
    const held=position();messages.splice(0,0,{type:'tool',text:'Inserted tool',id:'new'});view.render();await frame();
    const insertion=!!position() && position()===held && Math.abs(position().getBoundingClientRect().top-top)<2 && Number(position().dataset.messageIndex)===messages.indexOf(message);
    messages.splice(0,1);view.render();await frame();
    const removal=!!position() && position()===held && Math.abs(position().getBoundingClientRect().top-top)<2;
    held.tabIndex=0;held.focus({preventScroll:true});view.render();await frame();
    const focusRetained=document.activeElement===held;
    scroll.scrollTop=0;scroll.dispatchEvent(new Event('scroll'));await frame();
    const offscreenFocusRetained=held.isConnected && document.activeElement===held;
    const focusBounded=root.querySelectorAll('.message').length<=65;
    return {passed:heightUpdate && insertion && removal && focusRetained && offscreenFocusRetained && focusBounded,heightUpdate,insertion,removal,focusRetained,offscreenFocusRetained,focusBounded};
  }finally{view.dispose();scroll.remove();if(previousFocus?.isConnected)previousFocus.focus({preventScroll:true});}
};
'installed';

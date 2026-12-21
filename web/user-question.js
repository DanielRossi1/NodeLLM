import { openDialog } from './dialog-open.js';
// Only the live session can open a question. Saved cards cannot submit or grant permissions.
// "Not now" (and Escape) skips the question on the node: the model continues without an answer and is told so.
// The card is inline, beside the composer, and not modal: the header, drawer, tabs and conversation stay usable while it waits.
export function controller(client,active){
 let dialog=null,current=null,expected=null,loading=null,disposed=false,failures=0,nextAttempt=0;
 const element=(tag,text)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;return node;};
 const close=()=>{const node=dialog;dialog=null;node?.close();node?.remove();};
 async function open(id){
  if(disposed||!active())return;
  if(expected!==id){expected=id;failures=0;nextAttempt=0;}
  if(loading)return loading;
  loading=(async()=>{
   const run=await client(`/api/tools/runs/${id}`);
   if(disposed||!active()||expected!==id||run.tool!=='user.ask'||run.state!=='WAITING_INPUT')return;
   const choices=run.questionChoices||JSON.parse(run.arguments.choices);
   if(!Array.isArray(choices)||choices.some(value=>typeof value!=='string'))throw Error('Invalid question options');
   close();current=id;const node=element('dialog');dialog=node;node.className='user-question';node.setAttribute('aria-labelledby','user-question-title');
   node.oncancel=event=>{event.preventDefault();skip();};
   node.onkeydown=event=>{if(event.key==='Escape'){event.preventDefault();skip();}};
   // The browser closed it (not this card): the node still waits for an answer, so the question is skipped explicitly.
   node.onclose=()=>{if(dialog===node)skip();};
   const form=element('form'),title=element('h2',run.arguments.question);title.id='user-question-title';
   const note=element('p','Choose a suggestion or write your own answer.'),list=element('div');list.className='user-question-options';
   let selected='';
   const free=element('textarea');free.id='user-question-free';free.rows=3;free.maxLength=2000;free.placeholder='Your answer…';
   // The node sends exactly three suggestions; a card never shows more than three, and the free-text field is always there.
   for(const [index,text] of choices.slice(0,3).entries()){
    const label=element('label'),input=element('input');input.type='radio';input.name='question-choice';input.value=String(index);
    input.onchange=()=>{selected=text;free.value='';};label.append(input,element('span',text));list.append(label);
   }
   free.oninput=()=>{selected='';list.querySelectorAll('input').forEach(input=>input.checked=false);};
   const label=element('label','Or use your own words');label.htmlFor=free.id;
   const status=element('p');status.className='error small';status.setAttribute('role','status');
   const actions=element('div');actions.className='page-actions';
   const later=element('button','Not now');later.type='button';later.onclick=()=>skip();
   const send=element('button','Send answer');send.type='submit';send.className='primary';actions.append(later,send);
   form.append(title,note,list,label,free,status,actions);node.append(form);
   // Beside the composer in the chat column (never over it); outside the chat view the card floats at the bottom.
   const composer=document.querySelector('#composer');if(composer?.parentElement)composer.parentElement.insertBefore(node,composer);else document.body.append(node);
   const controls=()=>form.querySelectorAll('button,input,textarea');
   const fail=(captured,message)=>{if(dialog===captured){status.textContent=message;controls().forEach(control=>control.disabled=false);}};
   // Skip and answer share one path: the card stays until the node accepts the request, and a refused request is shown.
   let sending=false;
   const submitRequest=async(captured,path,options)=>{
    if(sending)return;sending=true;controls().forEach(control=>control.disabled=true);
    try{if(disposed||!active())throw Error('This request is no longer active.');await client(path,options);if(dialog===captured)close();}
    catch(error){fail(captured,error.message);}
    finally{sending=false;}
   };
   function skip(){return submitRequest(node,`/api/tools/runs/${id}`,{method:'DELETE'});}
   form.onsubmit=event=>{
    event.preventDefault();const answer=free.value.trim()||selected;if(!answer){status.textContent='Choose a suggestion or enter an answer.';return;}
    return submitRequest(node,`/api/tools/runs/${id}/answer`,{method:'POST',body:JSON.stringify({answer})});
   };
   openDialog(node,{modal:false});(list.querySelector('input')||free).focus();
  })();try{await loading;}finally{loading=null;}
 }
 return {open,update(run){
  const id=run.state==='WAITING_USER'?run.activeTool:null;
  if(expected!==id){expected=id;current=null;failures=0;nextAttempt=0;close();}
  if(!id)return;
  // Retry only the read, never an answer POST. The card remains manually reopenable after three failures.
  if(current!==id&&!loading&&failures<3&&Date.now()>=nextAttempt)open(id).catch(()=>{if(expected===id){failures++;nextAttempt=Date.now()+1000;}});
 },dispose(){disposed=true;expected=null;close();}};
}

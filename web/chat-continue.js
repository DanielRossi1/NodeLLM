import {onUserReset} from './api.js';
let binding=null;
// Sign-out or another key: the continue button of the previous chat is detached; the open chat binds again.
onUserReset(()=>{binding=null;});
export const instruction='Continue answering my preceding request in its original language. Your previous response reached its output limit. If you were still reasoning, give the final answer directly. Otherwise continue where the answer stopped, without repeating it.';
export function eligible(messages,index,busy=false) {
  const message=messages[index];
  return !busy && message?.type==='assistant' && message.finishReason==='LENGTH' && message.complete!==false &&
    messages.filter(item=>item.type!=='tool').at(-1)===message;
}
export function bind(read,send) {
  const current={read,send};binding=current;
  return()=>{if(binding===current)binding=null;};
}
export function update(root,message,index,busy) {
  const state=binding?.read(),visible=!!state&&eligible(state.messages,index,false);
  if(!visible&&!root.dataset.continueAvailable)return;
  const old=root.querySelector('[data-continue]');
  if(!visible){old?.remove();delete root.dataset.continueAvailable;return;}
  root.dataset.continueAvailable='true';
  const button=old||document.createElement('button');button.type='button';button.dataset.continue='true';button.className='secondary';
  button.textContent='Continue response';button.disabled=busy;
  button.onclick=async()=>{
    const current=binding;if(!current)return;
    const state=current.read();if(state.messages[index]!==message || !eligible(state.messages,index,state.busy))return;
    button.disabled=true;
    try{await current.send(instruction);}catch(error){const note=document.querySelector('#message-actions-note');if(note)note.textContent=error.message;}
  };
  if(!old)root.append(button);
}

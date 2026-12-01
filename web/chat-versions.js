import {render} from './workspace-integrity.js';
export function update(state,busy,choose) {
  render(document.querySelector('#chat-integrity'),state.integrity);
  const root=document.querySelector('#chat-versions');if(!root)return;
  const select=root.querySelector('select');root.hidden=state.branches.length<2;select.disabled=busy;
  const signature=state.branches.map(item=>item.id).join(',');
  if(select.dataset.signature!==signature) {
    select.replaceChildren();state.branches.forEach((item,index)=>{
      const option=document.createElement('option');option.value=item.id;
      option.textContent=`Version ${index+1}${item.branchMode==='edit'?' · edited':item.branchMode==='regenerate'?' · regenerated':''}`;select.append(option);
    });select.dataset.signature=signature;
  }
  select.value=state.id||'';select.onchange=async()=>{
    const id=select.value;select.disabled=true;
    try{if(await choose(id)===false)select.value=state.id;}catch(error){document.querySelector('#message-actions-note').textContent=error.message;select.value=state.id;}finally{select.disabled=busy;}
  };
}

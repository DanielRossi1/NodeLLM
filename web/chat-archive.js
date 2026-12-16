import {jsonBytes} from './message-budget.js';
const send = (state,path,body,method='POST') => state.client(path,{method,body:JSON.stringify(body)});
const metadata = message => Object.fromEntries(Object.entries(message).filter(([key,value])=>key!=='text' && value!==undefined));
function prefix(left,right) {
  let index=0; while(index<left.length && index<right.length && left[index]===right[index]) index++;
  if(index && /[\uD800-\uDBFF]/.test(left[index-1])) index--; return index;
}
function cut(text,start) {
  let end=Math.min(text.length,start+8192);
  if(end<text.length && /[\uD800-\uDBFF]/.test(text[end-1])) end--; return end;
}
export async function save(state,messages,active) {
  if(!state.paged) {
    if(!active()) return;
    const header=state.id ? await send(state,`/api/chats/${state.id}/migrate`,{}) : await send(state,'/api/chats/archive',{title:state.title,...(state.projectId?{projectId:state.projectId}:{}),...(state.contextEdited?{contextEdited:true}:{}),...(state.kind?{kind:state.kind}:{})});
    state.id=header.id;state.version=header.version;state.paged=true;state.contextCommitted=!!header.contextEdited;
  }
  if(state.contextEdited && !state.contextCommitted){
    if(!active())return;
    const header=await send(state,`/api/chats/${state.id}/detach`,{expectedVersion:state.version});
    state.version=header.version;state.contextCommitted=true;
  }
  if(messages.length<state.saved.length) throw new Error('To keep versions, edit the conversation in a new branch.');
  for(const [index,message] of messages.entries()) {
    if(!active()) return;
    if(index>=state.saved.length) {
      const initial={...metadata(message),text:'',complete:false};
      const header=await send(state,`/api/chats/${state.id}/messages`,{expectedVersion:state.version,messages:[initial]});
      state.version=header.version;state.saved.push(initial);
    }
    const old=state.saved[index]; const final=metadata(message);
    if(old.text===message.text && JSON.stringify(metadata(old))===JSON.stringify(final)) continue;
    let offset=prefix(old.text,message.text), cursor=offset,finished=false;
    do {
      if(!active()) return;
      const end=cut(message.text,cursor);let last=end===message.text.length;
      let changes=last ? Object.fromEntries([...new Set([...Object.keys(metadata(old)),...Object.keys(final)])].map(key=>[key,final[key]??null])) : {complete:false};
      const chunk=message.text.slice(cursor,end);
      if(last && chunk && jsonBytes({expectedVersion:state.version,offset,text:chunk,changes})>64000){last=false;changes={complete:false};}
      if(jsonBytes({expectedVersion:state.version,offset,text:chunk,changes})>64000)throw new Error('Message details exceed the transport limit.');
      const header=await send(state,`/api/chats/${state.id}/messages/${index}`,{expectedVersion:state.version,offset,text:chunk,changes},'PATCH');
      state.version=header.version;state.saved[index]={...old,text:message.text.slice(0,end),...(last?final:{complete:false})};
      if(last) state.saved[index]={...message};
      cursor=end;offset=end;finished=last;
    } while(!finished);
  }
}
export async function load(client,header,active) {
  const messages=[]; let start=0;
  do {
    if(!active()) return null;
    const page=await client(`/api/chats/${header.id}/rows/${start}`);
    if(page.version!==header.version) throw new Error('The chat changed while loading. Reopen it.');
    messages.push(...page.messages);start=page.next;
  } while(start!==undefined && start!==null);
  return messages;
}

import * as api from './api.js';
import * as archive from './chat-archive.js';
import {suspended} from './workspace-integrity.js';
import {projectId} from './work-context.js';
import {range,without} from './chat-exchange.js';
import {normalize} from './chat-recovery.js';
import {liveProjectId} from './chat-project-binding.js';
let current={},queue=Promise.resolve(),epoch=0,branches=[];
export const contextEdited=()=>!!current.contextEdited;
export const versions=()=>({id:current.id,branches,integrity:current.integrity});
export const chatKind=()=>current.kind;
/** A chat's kind is fixed when it is first saved. An empty chat that is not saved yet may take the kind of its first exchange. */
export function claim(kind,empty){
  // A non-empty chat without a stored kind (an older record) is a text chat: an image exchange cannot adopt it.
  if(!current.kind&&!empty)current.kind='text';
  if(!current.kind||(empty&&!current.id))current.kind=kind;
  return current.kind===kind;
}
export function reset(){epoch++;current={projectId:projectId(),id:null,title:'',client:null,paged:false,version:0,saved:[],contextEdited:false,contextCommitted:false,kind:null};queue=Promise.resolve();branches=[];}
reset();
api.onUserReset(reset); // sign-out or another key: the open chat and its branches are forgotten
/** One-line title from the first user message: whitespace and control characters (newlines, tabs) collapse to one space; the server applies the same rule. */
export const newChatTitle = text => text.replace(/[\s\u0000-\u001f\u007f\u2028\u2029]+/g,' ').trim().slice(0,100).replace(/[\uD800-\uDBFF]$/,'').trim();
export async function save(messages) {
  if(!messages.length || !api.connected()) return;
  const generation=epoch,state=current;
  state.client ||= api.sessionClient();state.title ||= newChatTitle(messages.find(message=>message.type==='user')?.text||'')||'New chat';
  const snapshot=messages.map(message=>({...message}));
  const active=()=>generation===epoch;
  const work=async()=>{
    if(!active()) return;
    const profile=await state.client('/api/profile');if(!active() || !profile.historyEnabled) return;
    state.projectId=await liveProjectId(state.client,state.projectId);if(!active()) return; // A deleted project is not sent: the chat returns to Chat.
    const body={title:state.title,messages:snapshot,...(state.projectId?{projectId:state.projectId}:{}),...(state.kind?{kind:state.kind}:{})};
    if(state.contextEdited || state.paged || snapshot.length>96 || new TextEncoder().encode(JSON.stringify(body)).length>48000) await archive.save(state,snapshot,active);
    else {
      const id=state.id,result=await state.client(id?`/api/chats/${id}`:'/api/chats',{method:id?'PUT':'POST',body:JSON.stringify(body)});
      state.id=result.id;state.saved=snapshot.map(message=>({...message}));
    }
    if(!active()) return;
    window.dispatchEvent?.(new Event('nodellm:history'));
    return true; // Written: history on and this snapshot stored; every skip resolves undefined.
  };
  const pending=queue.catch(()=>{}).then(work);queue=pending;return pending;
}
/** A request refused because the user changed belongs to the previous user: the operation ends with no result and no error. */
const endedQuietly = async work => { try { return await work(); } catch (error) { if (error?.code === 'SESSION_ENDED') return null; throw error; } };
export const load = id => endedQuietly(() => loadChat(id));
async function loadChat(id) {
  reset();const state=current,generation=epoch;state.client=api.sessionClient();
  const chat=await state.client(`/api/chats/${id}`);if(generation!==epoch) return null;
  const rows=chat.paged?await archive.load(state.client,chat,()=>generation===epoch):chat.messages;
  if(generation!==epoch || !rows) return null;
  Object.assign(state,{projectId:chat.projectId||null,id:chat.id,kind:chat.kind||null,title:chat.title,paged:!!chat.paged,version:chat.version||0,contextEdited:!!chat.contextEdited,contextCommitted:!!chat.contextEdited,saved:rows.map(message=>({...message}))});
  try{const family=await state.client(`/api/chats/${id}/branches`);if(generation!==epoch)return null;branches=family.branches;}
  catch(error){if(generation!==epoch)return null;if(error.status!==503||error.code!=='WORKSPACE_DAMAGED')throw error;state.integrity=suspended();}
  return rows.map(normalize);
}
export const fork = (messages,index,mode,text) => endedQuietly(() => forkChat(messages,index,mode,text));
async function forkChat(messages,index,mode,text) {
  await save(messages);const state=current,generation=epoch;
  if(!state.id)throw new Error('Enable history in Profile to keep versions.');
  await archive.save(state,messages,()=>generation===epoch);
  if(generation!==epoch)return null;
  const result=await state.client(`/api/chats/${state.id}/fork`,{method:'POST',body:JSON.stringify({expectedVersion:state.version,index,mode,...(text===undefined?{}:{text})})});
  if(generation!==epoch)return null;
  return load(result.id);
}

export const remove = (messages,index) => endedQuietly(() => removeExchange(messages,index));
async function removeExchange(messages,index) {
  const generation=epoch;await queue;if(generation!==epoch)return null;
  const state=current,active=()=>generation===epoch;state.client ||= api.sessionClient();
  const profile=await state.client('/api/profile');if(!active())return null;
  const enabled=profile.historyEnabled;
  if(enabled){await save(messages);if(!active())return null;}
  if(!state.id){state.contextEdited=true;return without(messages,index);}
  const start=range(messages,index).start,persisted=state.saved;
  if(enabled)await archive.save(state,messages,active);
  else await archive.save(state,persisted,active); // Migration only; never save new text while history is off.
  if(!active())return null;
  let header;
  if(start<state.saved.length){
    header=await state.client(`/api/chats/${state.id}/remove`,{method:'POST',body:JSON.stringify({expectedVersion:state.version,index:start})});
  }else {
    header=await state.client(`/api/chats/${state.id}/detach`,{method:'POST',body:JSON.stringify({expectedVersion:state.version})});
  }
  if(!active())return null;
  const result=without(messages,index),saved=start<state.saved.length?without(state.saved,start):state.saved;
  state.version=header.version;state.contextEdited=true;state.contextCommitted=true;state.saved=saved.map(message=>({...message}));
  if(header.attachmentCleanupPending)document.querySelector('#message-actions-note').textContent='Exchange deleted. Attachment cleanup is incomplete: check free storage.';
  window.dispatchEvent?.(new Event('nodellm:history'));return result;
}

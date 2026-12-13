import * as admission from './admission.js';
import * as api from './api.js';
import * as historyStore from './chat-history.js';
import { JobSession } from './job-session.js';
import * as tools from './tool-controls.js';
import { ConversationSession } from './conversation-session.js';
import * as messageRenderer from './message-renderer.js';
import * as context from './chat-context.js';
import * as attachments from './chat-attachments.js';
import * as actions from './message-actions.js';
import * as versions from './chat-versions.js';
import * as timelineView from './message-timeline.js';
import * as draft from './chat-draft.js';
import * as recovery from './chat-recovery.js';
import {follow as followResponse} from './chat-follow.js';
import * as continuation from './chat-continue.js';import {withSaveLimit} from './save-limit.js';import {confirmAction} from './confirm-dialog.js';import * as imageGeneration from './image-generation.js';import * as imageChat from './image-chat.js';
let messages = [], activeSession = null, submitting = false, opening = false, version = 0,timeline=null,pendingTools=new Set(),animatedMessages=new WeakSet();
export const busy=()=>!!activeSession || submitting || opening;
const record=(type,text,fields={})=>({type,text,createdAt:Date.now(),...fields});
export async function appendImageExchange(prompt,assistant){messages.push(record('user',prompt));messages.push(assistant);paint();await persist();}
export async function appendImageError(prompt,text){messages.push(record('user',prompt));messages.push(record('error',text));paint();await persist();}
export async function reset() { await clear(false); } async function clear(openingChat) {
  const session = activeSession, captured=++version; historyStore.reset();draft.clear();tools.resetSkills(); activeSession = null; submitting = false; opening=openingChat;messages = []; paint();
  await attachments.reset();
  if (session) await session.cancel();
  return captured;
}
export async function discardAllowed(){return !(draft.pending()||attachments.pending())||await confirmAction({title:'Discard unsent message?',text:'Discard the unsent chat message and its attached documents?',confirmLabel:'Discard'});}
export async function open(id,beforeOpen=()=>{}) {
  if(busy())throw new Error('Stop or wait for the response before switching chats.');
  if(!await discardAllowed())return false;
  beforeOpen();return restore(id);
}
async function restore(id) {
  const captured=await clear(true);if(captured!==version)return;
  try { const restored=await historyStore.load(id);if(captured!==version || !restored)return;messages=restored;await tools.restoreSkills(id);
  paint();
  const pending = recovery.pending(messages);
  if (pending) {
    const toolRun=!!pending.runId || pending.admissionKind==='conversation';
    const session = toolRun?new ConversationSession(api.sessionClient(),pending.runId):new JobSession(api.sessionClient(),pending.jobId);
    if(pending.admissionId)session.requestId=pending.admissionId;
    activeSession = session; paint();
    follow(session,pending,captured,toolRun).catch(error => { if (captured === version) recovery.failure(messages,pending,error); })
      .finally(() => { if (captured === version) { activeSession = null; paint(); void persist(); } });
  }
  }catch(error){if(captured===version)throw error;}finally{if(captured===version){opening=false;paint();}}
}
async function persist() {
  const captured = version;
  try { return await withSaveLimit(historyStore.save(messages))===true; }
  catch (error) { if (captured === version) noteSaveFailure(error); return false; }
}
// One notice per failing run: later failures update its text instead of stacking rows between tool cards and approvals.
function noteSaveFailure(error) {
  const text=`History not saved: ${error.message}`,existing=messages.find(message=>message.historyNotice);if(existing){existing.text=text;paint();return;}
  const notice=record('error',text);Object.defineProperty(notice,'historyNotice',{value:true});messages.push(notice);paint();
}
export function paint() {
  const toggle=document.querySelector('#history-toggle');if(toggle)toggle.disabled=busy();document.querySelectorAll?.('[data-chat-mode]')?.forEach(b=>b.disabled=busy()); const imageMode=!!imageGeneration.imageModel();document.querySelector('#composer')?.toggleAttribute?.('hidden',imageMode);document.querySelector('#chat-mode')?.toggleAttribute?.('hidden',imageMode);
  const list = document.querySelector('#messages'); if (!list) return;
  pendingTools=new Set(messages.filter(message=>message.type==='tool' && !message.complete).map(message=>message.runId));
  const scroll = document.querySelector('#chat-scroll');
  const bottom = !scroll || scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight < 100;
  document.querySelector('#welcome').hidden = messages.length > 0 || opening; list.hidden = !messages.length;
  const loading=document.querySelector('#chat-loading');if(loading)loading.hidden=!opening;
  if(timeline)timeline.render();
  else {while (list.children.length > messages.length) list.lastChild.remove();for (const [index,message] of messages.entries()) {
    let element = list.children[index]; if (!element) { element = document.createElement('div'); list.append(element); }
    draw(element,message,index);
  }}
  const send = document.querySelector('#composer [type=submit]'); send.disabled = busy() || !attachments.ready(); send.hidden = !!activeSession || opening;
  const stop = document.querySelector('#stop-generation'); stop.hidden = !activeSession && !opening; stop.disabled = !!activeSession?.cancelRequested;
  stop.setAttribute('aria-label',opening?'Stop opening chat':'Stop response');
  versions.update(historyStore.versions(),busy(),open);
  if (!timeline && scroll && bottom) scroll.scrollTop = scroll.scrollHeight;
}
function draw(element,message,index){element.hidden=message.type==='assistant' && message.outputStarted===false && pendingTools.has(message.runId);const fresh=!animatedMessages.has(message);if(fresh)animatedMessages.add(message);element.className=`message ${message.type}${fresh||element.classList?.contains('enter')?' enter':''}${element.classList?.contains?.('holding')?' holding':''}`;messageRenderer.update(element,message,message.approvalCall && activeSession instanceof ConversationSession && activeSession.id===message.runId && !activeSession.cancelRequested ? (id,allow)=>activeSession.approve(id,allow,message.approvalCall) : null);actions.update(element,message,index,busy());continuation.update(element,message,index,busy());}
export function bind(openLogin) {
  const draftCleanup=draft.bind(); const imageCleanup=imageChat.bind({client:()=>api.sessionClient(),busy,appendExchange:appendImageExchange,appendError:appendImageError,record}); const imageModelCleanup=imageGeneration.subscribe(()=>paint());
  const cleanup = tools.bind();
  const attachmentCleanup=attachments.bind(paint);
  const actionCleanup=actions.bind(()=>({messages,busy:busy()}),branch);
  const continueCleanup=continuation.bind(()=>({messages,busy:busy()}),async text=>{if(busy())return;messages.push(record('user',text));timeline?.follow();await generate(text,[],null);});
  const jump=document.querySelector('#chat-jump');
  timeline=timelineView.bind(document.querySelector('#messages'),document.querySelector('#chat-scroll'),()=>messages,draw,atEnd=>{if(jump)jump.hidden=atEnd||!messages.length;});
  if(jump)jump.onclick=()=>timeline?.follow();
  const deleted=event=>{const state=historyStore.versions();if(state.id===event.detail.familyId || state.branches.some(item=>(item.familyId||item.id)===event.detail.familyId))reset().catch(()=>{});}; const cleared=()=>reset().catch(()=>{});
  window.addEventListener?.('nodellm:chat-deleted',deleted);window.addEventListener?.('nodellm:chats-cleared',cleared);
  const input = document.querySelector('#prompt');
  input.oninput = () => { input.style.height = 'auto'; input.style.height = `${Math.min(input.scrollHeight,160)}px`; };
  input.onkeydown = event => { if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) { event.preventDefault(); document.querySelector('#composer').requestSubmit(); } };
  document.querySelector('#composer').onsubmit = event => submit(event,openLogin);
  document.querySelector('#stop-generation').onclick = async () => {
    if(opening){await reset();return;}
    const session = activeSession; if (!session) return;
    try { await session.cancel(); }
    catch (error) { session.cancelRequested = false; messages.push(record('error',error.message)); }
    paint();
  };
  paint(); return()=>{draftCleanup();imageCleanup();imageModelCleanup();cleanup();attachmentCleanup();actionCleanup();continueCleanup();timeline?.dispose();timeline=null;window.removeEventListener?.('nodellm:chat-deleted',deleted);window.removeEventListener?.('nodellm:chats-cleared',cleared);};
}
const follow=(session,answer,captured,toolRun)=>followResponse(session,answer,{messages,toolRun,active:()=>captured===version,persist,paint});
async function submit(event,openLogin) {
  event.preventDefault(); if (!api.connected()) { openLogin(); return; }
  if (busy()) return;
  const input = document.querySelector('#prompt'), text = input.value.trim(); if (!text) return;
  if(!attachments.ready())return;
  let extra;try{extra=draft.request(tools.chosen());}catch(error){document.querySelector('#message-actions-note').textContent=error.message;return;}
  const files=attachments.take();
  const previous = historyStore.contextEdited()?null:context.previousRun(messages);
  messages.push(record('user',text,files.length ? {attachments:files} : {})); input.value = '';draft.clear(); if (input.style) input.style.height = 'auto';
  timeline?.follow(); // Sending always shows the new exchange, wherever the reader was.
  await generate(text,files,previous,extra);
}
async function branch(index,mode,text) {
  if(busy())return;const captured=version;submitting=true;paint();
  try {
    const restored=await (mode==='delete'?historyStore.remove(messages,index):historyStore.fork(messages,index,mode,text));if(captured!==version || !restored)return;
    messages=restored;const user=messages.at(-1);paint();
    if(mode!=='delete')await generate(user.text,user.attachments||[],null);
  }finally{if(captured===version){submitting=false;paint();}}
}
async function generate(text,files,previous,extra={}) {
  const captured = version, selected = extra.preset ? tools.chosen() : tools.mode(), client = api.sessionClient(); // presets run without automatic tools
  const session = selected.length ? new ConversationSession(client) : new JobSession(client);
  activeSession = session; submitting = true; paint();
  let answer,stored=false;
  try {
    await tools.flush(); await persist(); if (captured !== version) return;
    const parameters = tools.preferences();
    let prepared = selected.length && previous ? {body:{previousRun:previous,messages:[{role:'user',content:text,...(files.length?{attachments:files.map(file=>file.id)}:{})}],parameters,tools:selected},transportRemovedTurns:0,transportRemovedMessages:0}
      : context.prepare(messages,parameters,selected.length ? {tools:selected} : extra);
    const kind=selected.length?'conversation':'job';
    answer = record('assistant','Waiting for admission…',{complete:false,outputStarted:false,reasoningPrefilled:tools.reasoningPrefilled(),...(selected.length?{toolReasoningPrefilled:tools.reasoningPrefilled()}:{})});
    admission.prepare(session,answer,kind);messages.push(answer);
    await withSaveLimit(historyStore.save(messages));if(captured!==version)return; // Save correlation before POST, respecting history-off.
    prepared = await context.submitContinuation(session,answer,prepared,messages,parameters,selected);
    if (captured !== version) { await session.cancel(); return; }
    admission.attach(session,answer,kind);
    Object.defineProperties(answer,{transportRemovedTurns:{value:prepared.transportRemovedTurns,writable:true},transportRemovedMessages:{value:prepared.transportRemovedMessages,writable:true}});
    stored=await persist(); await follow(session,answer,captured,!!selected.length);
  } catch (error) {
    const kept=recovery.reconnectable(session,answer,error,stored); // saved and attached: keep it on the node, reopening reconnects
    if (captured === version) {if(kept)recovery.failure(messages,answer,error);else{admission.failed(session,answer,error);if(!answer?.admissionId && answer?.type!=='error')messages.push(record('error',error.message));}}
    let cancelled=false;
    if(!kept)try { await session.cancel(); cancelled=true; } catch (failure) { if (captured === version) messages.push(record('error',`Cancellation not confirmed: ${failure.message}`)); }
    if (!kept && captured === version && (cancelled || error?.status===404)) recovery.abandon(messages,answer); // a run nobody follows any more never waits again
  } finally { if (captured === version) { activeSession = null; submitting = false; paint(); void persist(); } } // The save runs in the background: busy clears at once.
}

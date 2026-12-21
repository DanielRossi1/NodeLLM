import * as admission from './admission.js';
import * as api from './api.js';
import * as historyStore from './chat-history.js';
import { JobSession } from './job-session.js';
import * as tools from './tool-controls.js';
import { ConversationSession, runBody } from './conversation-session.js';
import * as messageRenderer from './message-renderer.js';
import * as context from './chat-context.js';
import * as attachments from './chat-attachments.js';
import * as actions from './message-actions.js';
import * as versions from './chat-versions.js';
import * as timelineView from './message-timeline.js';
import * as draft from './chat-draft.js';
import * as recovery from './chat-recovery.js';
import {follow as followResponse} from './chat-follow.js';
import * as continuation from './chat-continue.js';import {withSaveLimit} from './save-limit.js';import {confirmAction} from './confirm-dialog.js';import * as imageGeneration from './image-generation.js';import * as imageChat from './image-chat.js';import {paintEmptyState} from './chat-empty-state.js';import {replaceIn} from './image-run.js';import {paintKind} from './chat-kind-view.js';import {speech} from './speech-reader.js';
import {createChatHandsfree} from './handsfree-chat.js';
import {bindDictation} from './dictation-ui.js';
import {sync as syncComposerAction} from './composer-action.js';

// A hands-free answer is followed by the chat's own run follower: the same rows, tool cards, approval and question cards as a typed message.
function attachVoiceRun(runId, onRun) {
  if (messages.some(message => message.type === 'assistant' && message.runId === runId)) return;
  const captured = version;
  const answer = record('assistant', 'Response in progress…', { complete: false, outputStarted: false, runId, reasoningPrefilled: tools.reasoningPrefilled(), toolReasoningPrefilled: tools.reasoningPrefilled() });
  messages.push(answer); paint();
  const session = new ConversationSession(api.sessionClient(), runId);
  session.observe(onRun);
  void follow(session, answer, captured, true)
    .catch(error => { if (captured === version) { answer.complete = true; answer.text = error.message; } })
    .finally(() => { if (captured === version) { paint(); void persist(); } });
}
const handsfree = createChatHandsfree({
  messages: () => messages, record: (...args) => record(...args), persist: () => persist(), paint: () => paint(), follow: () => timeline?.follow(),
  attachRun: (runId, onRun) => attachVoiceRun(runId, onRun),
});
let resumeImages = async () => {}, messages = [], activeSession = null, submitting = false, opening = false, version = 0,timeline=null,pendingTools=new Set(),animatedMessages=new WeakSet(),imageGenerating=false;
export const busy=()=>!!activeSession || submitting || opening || imageGenerating; /* A question waiting for the person does not hold navigation: the turn stays on the node and reattaches when the chat is reopened. */const questionWaiting=()=>activeSession instanceof ConversationSession && activeSession.waitingForUser && !activeSession.cancelRequested;export const navigationLocked=()=>busy() && !questionWaiting(); /* Sign-out, key change or revoked key: the open chat is cleared at once; its requests end quietly, because the guarded client refuses them. */ api.onUserReset(() => { imageGenerating = false; clear(false).catch(error => { if (error?.code !== 'SESSION_ENDED') globalThis.console?.error?.('Chat reset failed', error); }); });
const record=(type,text,fields={})=>({type,text,createdAt:Date.now(),...fields});
async function beginImage(prompt,placeholder){messages.push(record('user',prompt),placeholder);paint();await persist();} /* An image exchange never joins a text chat: a non-empty text chat is saved and an image chat is started instead. */ export async function startImage(){if(!historyStore.claim('image',!messages.length)){await persist();await reset('image');}}
async function replaceImage(target,replacement=target){if(!replaceIn(messages,target,replacement))return;paint();await persist();}
export async function reset(kind=imageGeneration.imageModel()?'image':'text') { if(questionWaiting())activeSession.detached=true; await clear(false); historyStore.claim(kind,true); } async function clear(openingChat) {
  const session = activeSession, captured=++version; speech.cancel(); handsfree.stop(); historyStore.reset();draft.clear();tools.resetSkills(); activeSession = null; submitting = false; opening=openingChat;messages = []; paint();
  await attachments.reset();
  if (session) await session.cancel();
  return captured;
}
export async function discardAllowed(){return !(draft.pending()||attachments.pending())||await confirmAction({title:'Discard unsent message?',text:'Discard the unsent chat message and its attached documents?',confirmLabel:'Discard'});}
export async function open(id,beforeOpen=()=>{}) {
  if(navigationLocked())throw new Error('Stop or wait for the response before switching chats.');
  if(!await discardAllowed())return false;
  // Leaving a chat that waits for an answer keeps its run on the node; reopening the chat shows the question again.
  if(questionWaiting())activeSession.detached=true;
  beforeOpen();return restore(id);
}
async function restore(id) {
  const captured=await clear(true);if(captured!==version)return;
  try { const restored=await historyStore.load(id);if(captured!==version || !restored)return;messages=restored;await tools.restoreSkills(id);
  paint();resumeImages(messages);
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
  const toggle=document.querySelector('#history-toggle');if(toggle)toggle.disabled=navigationLocked();document.querySelectorAll?.('[data-chat-mode]')?.forEach(b=>b.disabled=busy()); const imageMode=!!imageGeneration.imageModel();paintKind({kind:historyStore.chatKind(),imageMode});document.querySelector('#chat-mode')?.toggleAttribute?.('hidden',imageMode);paintEmptyState();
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
  const send = document.querySelector('#composer [type=submit]'); send.disabled = busy() || !attachments.ready();
  const stop = document.querySelector('#stop-generation'); syncComposerAction(!!activeSession || opening); stop.disabled = !!activeSession?.cancelRequested;
  stop.setAttribute('aria-label',opening?'Stop opening chat':'Stop response');
  versions.update(historyStore.versions(),busy(),open);
  if (!timeline && scroll && bottom) scroll.scrollTop = scroll.scrollHeight;
}
function draw(element,message,index){element.hidden=message.type==='assistant' && message.outputStarted===false && pendingTools.has(message.runId);const fresh=!animatedMessages.has(message);if(fresh)animatedMessages.add(message);element.className=`message ${message.type}${fresh||element.classList?.contains('enter')?' enter':''}${element.classList?.contains?.('holding')?' holding':''}`;messageRenderer.update(element,message,message.approvalCall && activeSession instanceof ConversationSession && activeSession.id===message.runId && !activeSession.cancelRequested ? (id,allow)=>activeSession.approve(id,allow,message.approvalCall) : null);actions.update(element,message,index,busy());continuation.update(element,message,index,busy());}
export function bind(openLogin) {
  const draftCleanup=draft.bind(); const image=imageChat.bind({client:()=>api.sessionClient(),busy,chatToken:()=>version,record,beginImage,replaceImage,startImage,onRunning:run=>{imageGenerating=run;paint();}}); resumeImages=image.resume; const imageModelCleanup=imageGeneration.subscribe(()=>paint());
  const cleanup = tools.bind();
  const speechCleanup = speech.bindPlayer(document.querySelector('#speech-player')); speech.restore();
  const handsfreeCleanup = handsfree.bind({ openLogin, busy, note: text => { document.querySelector('#message-actions-note').textContent = text; } });
  const attachmentCleanup=attachments.bind(paint);
  const actionCleanup=actions.bind(()=>({messages,busy:busy()}),branch);
  const continueCleanup=continuation.bind(()=>({messages,busy:busy()}),async text=>{if(busy())return;messages.push(record('user',text));timeline?.follow();await generate(text,[],null);});
  const jump=document.querySelector('#chat-jump');
  timeline=timelineView.bind(document.querySelector('#messages'),document.querySelector('#chat-scroll'),()=>messages,draw,atEnd=>{if(jump)jump.hidden=atEnd||!messages.length;});
  if(jump)jump.onclick=()=>timeline?.follow();
  const deleted=event=>{const state=historyStore.versions();if(state.id===event.detail.familyId || state.branches.some(item=>(item.familyId||item.id)===event.detail.familyId))reset().catch(()=>{});}; const cleared=()=>reset().catch(()=>{});
  window.addEventListener?.('nodellm:chat-deleted',deleted);window.addEventListener?.('nodellm:chats-cleared',cleared);
  const input = document.querySelector('#prompt');
  input.oninput = () => { input.style.height = 'auto'; input.style.height = `${Math.min(input.scrollHeight,160)}px`; syncComposerAction(); };
  const dictationCleanup = bindDictation({ openLogin, note: text => { document.querySelector('#message-actions-note').textContent = text; } });
  input.onkeydown = event => { if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) { event.preventDefault(); document.querySelector('#composer').requestSubmit(); } };
  document.querySelector('#composer').onsubmit = event => submit(event,openLogin);
  document.querySelector('#stop-generation').onclick = async () => {
    speech.cancel();
    if(opening){await reset();return;}
    const session = activeSession; if (!session) return;
    try { await session.cancel(); }
    catch (error) { session.cancelRequested = false; messages.push(record('error',error.message)); }
    paint();
  };
  paint(); return()=>{dictationCleanup();handsfreeCleanup();handsfree.stop();speechCleanup();draftCleanup();image.cleanup();imageModelCleanup();cleanup();attachmentCleanup();actionCleanup();continueCleanup();timeline?.dispose();timeline=null;window.removeEventListener?.('nodellm:chat-deleted',deleted);window.removeEventListener?.('nodellm:chats-cleared',cleared);};
}
const follow=(session,answer,captured,toolRun)=>followResponse(session,answer,{messages,toolRun,active:()=>captured===version,persist,paint});
async function submit(event,openLogin) {
  event.preventDefault(); if (!api.connected()) { openLogin(); return; }
  if (busy()) return;
  const input = document.querySelector('#prompt'), text = input.value.trim(); if (!text) return;
  speech.cancel(); handsfree.stop();
  if(!attachments.ready())return;if(!historyStore.claim('text',!messages.length)){document.querySelector('#message-actions-note').textContent='This is an image chat. Load a text model to chat here.';return;}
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
    let prepared = selected.length && previous ? {body:{...runBody(selected,previous,parameters),messages:[{role:'user',content:text,...(files.length?{attachments:files.map(file=>file.id)}:{})}]},transportRemovedTurns:0,transportRemovedMessages:0}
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

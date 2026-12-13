import {splitReasoning} from './message-reasoning-split.js';
export {splitReasoning} from './message-reasoning-split.js';
import { render as markdown } from './message-markdown.js';
import {append as time} from './message-time.js';
import {render as reasoning} from './message-reasoning.js';
import {render as toolCard} from './message-tool.js';
import {render as files} from './chat-attachments.js';
import {render as recovery,parsingState} from './chat-recovery.js';
import {timingDetails} from './message-timings.js';
export function update(root,message,approval=null) {
  render(root,message,approval);
  for (const old of [...root.children]) if (old.dataset?.runNotice) old.remove();
  if (message.notice) { const note = document.createElement('p'); note.className = 'notice'; note.dataset.runNotice = 'true'; note.textContent = message.notice; root.append(note); }
}
function render(root,message,approval) {
  const partial=message.type==='error' && !!message.runId && message.outputStarted===true;root.dataset.partialResponse=String(partial);
  const stamp = JSON.stringify([message.type,message.runId,message.text,message.complete,message.reasoningPrefilled,message.outputStarted,message.contextWindow,message.timings,message.finishReason,message.createdAt,message.attachments,message.attachmentNotes,message.toolDetails,message.reasoning,message.reasoningTruncated,message.jobState,!!approval]);
  if (root.dataset.messageStamp === stamp) return;
  root.dataset.messageStamp = stamp; const wasOpen = root.querySelector('.reasoning')?.open || false;
  const toolOpen=root.querySelector('.tool-card')?.open || false;
  const timeOpen=root.querySelector('.message-time')?.open || false;root.replaceChildren();
  if(message.type==='tool' && toolCard(root,message,approval,toolOpen)){time(root,message.createdAt,timeOpen);return;}
  if (message.type !== 'assistant' && !partial || message.outputStarted === false) {
    if(message.type==='error' && message.reasoning){reasoning(root,message,{reasoning:null},wasOpen);const note=document.createElement('p');note.textContent=message.text;root.append(note);}
    else root.textContent=message.text;
    files(root,message);time(root,message.createdAt,timeOpen);return;
  }
  const state=parsingState(message),pieces=splitReasoning(message.text,!!message.reasoningPrefilled,state.complete,state.finishReason);
  if(partial && pieces.pending){pieces.pending=false;pieces.interrupted=true;}
  reasoning(root,message,pieces,wasOpen);
  const window = message.contextWindow;
  if (window && (window.removedTurns || window.transportRemovedTurns)) {
    const info = document.createElement('details'); info.className = 'message-context';
    const label = document.createElement('summary'); label.textContent = 'Context updated';
    const description = document.createElement('p'); description.textContent = `${(window.removedTurns||0)+(window.transportRemovedTurns||0)} earlier turns kept in history. Active window: ${window.promptTokensAfter} token; response reserve: ${window.reservedOutputTokens}.`;
    info.append(label,description);root.append(info);
  }
  timingDetails(root,message);
  if (pieces.interrupted && state.finishReason==='LENGTH') { const notice = document.createElement('p'); notice.className = 'notice'; notice.textContent = 'Response stopped during reasoning. Lower the thinking effort or increase the output limit.'; root.append(notice); }
  const answer = document.createElement('div'); answer.className = 'answer'; markdown(answer,pieces.answer); root.append(answer);
  if (state.finishReason==='LENGTH' && !pieces.interrupted) { const notice=document.createElement('p');notice.className='notice';notice.textContent='Response truncated: the token limit was reached.';root.append(notice); }
  if (state.finishReason==='REPETITION') { const notice=document.createElement('p');notice.className='notice';notice.textContent='Response stopped: the model kept repeating the same lines. Regenerate, or lower the thinking effort.';root.append(notice); }
  recovery(root,message);files(root,message);
  time(root,message.createdAt,timeOpen);
}

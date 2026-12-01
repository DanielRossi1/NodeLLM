import {displaySnapshot} from './conversation-output.js';
import * as admission from './admission.js';
import * as toolHistory from './tool-history.js';
import {snapshot as reasoningSnapshot} from './message-reasoning.js';
import * as recovery from './chat-recovery.js';
import {checkpoint} from './chat-checkpoint.js';
import {waitingNotice} from './waiting-model.js';

export async function follow(session,answer,{messages,toolRun,active,persist,paint}) {
  if(!await admission.resume(session,answer,toolRun?'conversation':'job',active,persist))return;
  const snapshots=checkpoint(persist,active);
  const show = result => {
    // The node's per-turn decision wins; older messages without it keep the ambiguous live text out of the answer.
    if (typeof result.reasoningPrefilled==='boolean') { if(toolRun)answer.toolReasoningPrefilled=result.reasoningPrefilled;else answer.reasoningPrefilled=result.reasoningPrefilled; }
    const prefilled=typeof answer.toolReasoningPrefilled==='boolean'?answer.toolReasoningPrefilled:true;
    const visible=displaySnapshot(result,toolRun,prefilled);
    if (toolRun) { toolHistory.append(messages,result);Object.assign(answer,reasoningSnapshot([...(Array.isArray(result.reasoning)?result.reasoning:[]),visible.reasoning])); answer.reasoningPrefilled = false; } // Run output is already parsed into final-answer text.
    answer.finishReason = result.finishReason || result.outcome?.reason;
    if(!toolRun)answer.jobState=result.state;
    const timings = result.timings || result.outcome?.timings; if (timings) answer.timings = timings;
    const window = result.contextWindow || result.outcome?.contextWindow;
    if (window) answer.contextWindow = {...window,transportRemovedTurns:(window.transportRemovedTurns||0)+(answer.transportRemovedTurns||0),transportRemovedMessages:(window.transportRemovedMessages||0)+(answer.transportRemovedMessages||0)};
    answer.outputStarted = !!(result.output || result.live);
    if (result.notice) answer.notice = result.notice;
    answer.text = visible.text || waitingNotice(result) || (toolRun ? toolHistory.status(result.state) : (result.state === 'QUEUED' ? 'Queued…' : 'Response in progress…'));paint();snapshots.mark();
  };
  try {
  const result = await session.follow(show,active);
  if (!active() || !result) return;
  show(result); recovery.finish(messages,answer,result);
  }finally{void snapshots.dispose(false).catch(() => {});} // The caller persists the final outcome once; a pending checkpoint save never holds the chat busy.
}

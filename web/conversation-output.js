import {splitReasoning} from './message-reasoning-split.js';
/** Keep preserved prose and current reasoning separate while a conversation turn streams. */
export function displaySnapshot(result,toolRun,prefilled=false) {
  if(toolRun && result.state==='GENERATING' && result.activeJob && result.live) {
    const pieces=splitReasoning(result.live,prefilled,false);
    return {text:[result.output,pieces.answer].filter(Boolean).join('\n\n'),reasoning:pieces.reasoning};
  }
  return {text:result.output || (!toolRun && result.live) || '',reasoning:null};
}
export const displayOutput=(result,toolRun,prefilled=false)=>displaySnapshot(result,toolRun,prefilled).text;

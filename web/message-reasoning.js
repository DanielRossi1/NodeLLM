import {boundedText} from './message-budget.js';
import {render as markdown} from './message-markdown.js';
/** The server's reasoning is display data; neither context preparation nor tool execution reads it. */
export function snapshot(blocks) {
  const source=(Array.isArray(blocks)?blocks:[]).filter(value=>typeof value==='string').slice(0,8).join('\n\n');
  const text=boundedText(source,24000);
  return {reasoning:text,reasoningTruncated:text!==source};
}
/** Measured reasoning tokens of the answer; null when the runtime did not report them. */
export function reasoningTokens(message) {
  const count=message.timings?.reasoningTokens;
  return Number.isFinite(count) && count>=0 ? count : null;
}
/** A reasoning block is shown only for reasoning text, or for measured reasoning tokens that produced no separable text. */
export function showsReasoningBlock(message,chunks) {
  if(chunks.length) return true;
  const tokens=reasoningTokens(message);
  return message.complete!==false && tokens!==null && tokens>0;
}
export function render(root,message,pieces,wasOpen) {
  const chunks=[message.reasoning,pieces.reasoning].filter(value=>typeof value==='string' && value.trim());
  if(!showsReasoningBlock(message,chunks))return;
  const details=document.createElement('details');details.className='reasoning';details.open=wasOpen || message.complete!==false;
  const summary=document.createElement('summary');summary.textContent=pieces.interrupted?'Reasoning interrupted':pieces.pending?'Reasoning in progress':'Reasoning';details.append(summary);
  for(const chunk of chunks){const body=document.createElement('div');markdown(body,chunk);details.append(body);}
  if(!chunks.length){const note=document.createElement('p');note.textContent=`${reasoningTokens(message)} reasoning tokens were generated, but no separate reasoning text was returned.`;details.append(note);}
  if(message.reasoningTruncated){const note=document.createElement('p');note.textContent='Partial view: reasoning exceeds the history limit.';details.append(note);}
  root.append(details);
}

/** Pure text separation shared by final and streaming presentation; never grants execution authority. One split rule, as in ReasoningText.kt. */
const codeSpan=/^[ \t]*(`{3,}|~{3,})[\s\S]*?^[ \t]*\1|`[^`\n]+`/gm;
const marker=/<think>[\s\S]*?<\/think>|<\/?think>/g;
const partialTail=/<(\/?)\s*([a-z_]*)[^<>]*$/i;
const knownNames=['tool_call','function','parameter','think'];
const codeSpans=text=>[...text.matchAll(codeSpan)].map(m=>[m.index,m.index+m[0].length]);
// Protocol markup a model may emit without a call (mirrors ProtocolMarkers.kt): closing or opening call, function and parameter tags, and template tokens.
const protocolOrphan=/<\/?\s*(tool_call|function|parameter)\b[^>\n]{0,80}>|<\|(im_start|im_end|endoftext)\|>/gi;
const removeMarkers=part=>part.replace(protocolOrphan,'').replace(marker,m=>m.startsWith('<think>')&&m.endsWith('</think>')?m:'');
/** Visible text without reasoning or protocol markers outside code: a closing marker is an orphan, an opening one only when unpaired. */
export function stripReasoningMarkers(text){
  let out='',last=0;
  for(const [start,end] of codeSpans(text)){out+=removeMarkers(text.slice(last,start))+text.slice(start,end);last=end;}
  return out+removeMarkers(text.slice(last));
}
/** An unfinished tag at the very end (`</parameter`, `<tool_ca`) is held back until it completes or proves to be text. */
export function holdPartialTail(text){
  const match=partialTail.exec(text); if(!match) return text;
  const name=match[2].toLowerCase(), unfinished=name.length>=3&&knownNames.some(known=>known.startsWith(name));
  const inCode=codeSpans(text).some(([start,end])=>match.index>=start&&match.index<end);
  return unfinished&&!inCode?text.slice(0,match.index):text;
}
const callOpening=/<\/?\s*(tool_call|function|parameter)\b/gi;
const fenceLine=/^[ \t]*(`{3,}|~{3,})/gm;
/** The text before a call markup outside closed code, and before an unclosed fence the call opened (mirrors ProtocolMarkers.withoutUnexecutedCall, without its note). */
export function cutUnexecutedCall(text){
  const spans=codeSpans(text);
  const match=[...text.matchAll(callOpening)].find(item=>!spans.some(([start,end])=>item.index>=start&&item.index<end));
  if(!match) return text;
  const before=text.slice(0,match.index);
  let open=null;
  for(const fence of before.matchAll(fenceLine)){
    if(!open){open=fence;continue;}
    if(fence[1][0]===open[1][0]&&fence[1].length>=open[1].length)open=null;
  }
  return (open?before.slice(0,open.index):before).trimEnd();
}
const visible=part=>holdPartialTail(stripReasoningMarkers(cutUnexecutedCall(part))).trim();
export function splitReasoning(text,prefilled = false,complete = true,finishReason = null) {
  const trimmed = text.trimStart(); const explicit = trimmed.startsWith('<think>');
  const source = explicit ? trimmed.slice(7) : text;
  const stopped=['LENGTH','CANCELLED','REPETITION'].includes(finishReason);
  if (!explicit && !prefilled) return {answer:visible(text),reasoning:null};
  const spans=codeSpans(source), inCode=index=>spans.some(([start,end])=>index>=start&&index<end);
  let end=source.indexOf('</think>');
  while(end>=0&&inCode(end)) end=source.indexOf('</think>',end+1);
  if(!explicit&&end>=0&&source.slice(0,end).includes('<think>')) end=-1;
  if (end >= 0) return {reasoning:source.slice(0,end).trim(),answer:visible(source.slice(end+8))};
  if (explicit || !complete || prefilled && stopped) return {reasoning:source.trim(),answer:'',pending:!complete,interrupted:complete && stopped};
  return {answer:visible(text),reasoning:null}; // A missing closing marker must never hide a final ordinary answer.
}

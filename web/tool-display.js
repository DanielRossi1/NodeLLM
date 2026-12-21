import {boundedText as fit,transportBytes} from './message-budget.js';
import {changeMeta} from './tool-change.js';
// Same limit as WorkspaceToolDetails.MAX_BYTES on the node: an oversized card is shortened here, so saving never fails on it.
export const DETAIL_BYTES=56000;
export function snapshot(call,result) {
  let truncated=false;const shorten=(value,budget)=>{const text=fit(value,budget);truncated ||= text!==value;return text;};
  const args=Object.fromEntries(Object.entries(call.arguments).map(([key,value])=>[key,shorten(value,16000/Math.max(1,Object.keys(call.arguments).length))]));
  const detail={name:call.name,arguments:args};
  if(result){
    detail.output=shorten(result.output,16000);
    if(result.failed)detail.failed=true;
    // Run output is split into stdout and stderr only when the node provides both streams.
    for(const key of ['stdout','stderr'])if(typeof result.metadata?.[key]==='string')detail[key]=shorten(result.metadata[key],16000);
    // Code-run card fields: the language, the source (file or inline), the exit status and the exception line of a failed run.
    for(const key of ['language','source','exception'])if(typeof result.metadata?.[key]==='string'&&result.metadata[key])detail[key]=shorten(result.metadata[key],1024);
    if(Number.isInteger(result.metadata?.exitStatus))detail.exitStatus=Math.min(255,Math.max(0,result.metadata.exitStatus));
    if(typeof result.metadata?.timedOut==='boolean')detail.timedOut=result.metadata.timedOut;
    const change=changeMeta(result.metadata);if(change)detail.change=change;
    // Browser cards carry a small preview made for the user only; the model never receives it.
    const preview=result.metadata?.thumbnail;if(typeof preview==='string'&&preview.length<=20000&&preview.startsWith('data:image/jpeg;base64,'))detail.thumbnail=preview;
    // Pictures the tool produced are stored for this user by the node: the card keeps only their attachment IDs and shows thumbnails.
    const pictures=result.metadata?.imageIds;if(Array.isArray(pictures)&&pictures.length&&pictures.length<=4&&pictures.every(id=>typeof id==='string'&&/^[0-9a-f-]{36}$/.test(id)))detail.imageIds=pictures;
    detail.sources=(result.sources||[]).slice(0,5).flatMap(source=>{
      if(fit(source.url,2048)!==source.url){truncated=true;return [];}
      return [{title:shorten(source.title,400),url:source.url}];
    });
    truncated ||= (result.sources||[]).length>5;
  }
  if(truncated)detail.truncated=true;
  return fitWithin(detail);
}
/** Halves the largest text of the card until the whole card fits the node limit; each step is recorded as truncation. */
function fitWithin(detail){
  let changed=false;
  for(let round=0;round<64 && transportBytes(detail)>DETAIL_BYTES;round++){
    if(!shrinkLargest(detail))break;changed=true;
  }
  if(changed)detail.truncated=true;
  return detail;
}
function shrinkLargest(detail){
  const slots=[];
  for(const key of ['output','stdout','stderr'])if(typeof detail[key]==='string')slots.push([detail,key]);
  if(typeof detail.change?.diff==='string')slots.push([detail.change,'diff']);
  for(const key of Object.keys(detail.arguments))slots.push([detail.arguments,key]);
  const [owner,key]=slots.reduce((best,slot)=>!best||slot[0][slot[1]].length>best[0][best[1]].length?slot:best,null)||[];
  if(!owner||owner[key].length<2)return false;
  const before=owner[key];owner[key]=fit(before,Math.floor(transportBytes(before)/2));
  if(owner===detail.change)detail.change.diffTruncated=true;
  return owner[key].length<before.length;
}

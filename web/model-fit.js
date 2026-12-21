import {assessment} from './model-memory.js';
import {speechLine} from './model-speech.js';
const IMAGE_VERDICTS={LIKELY_FITS:'Likely to fit',INSUFFICIENT:'Not enough',UNKNOWN:'Cannot determine'};
const gib=value=>`${(value/2**30).toFixed(2)} GiB`;
/** The image row's line and verdict state, from the payload's own numbers only: no RAM figure unless the payload gives one. */
function imageLine(memory){
  const state=IMAGE_VERDICTS[memory?.fit]?memory.fit:'UNKNOWN',verdict=IMAGE_VERDICTS[state];
  if(!memory)return {state,text:`${verdict} · no RAM estimate in the library`};
  const canvas=memory.imageWidth&&memory.imageHeight?`${memory.imageWidth}×${memory.imageHeight}`:null;
  const estimate=Number.isFinite(memory.estimatedRequiredBytes)&&canvas?`Estimated RAM at ${canvas}: ${gib(memory.estimatedRequiredBytes)}`:'Estimated RAM unknown';
  return {state,text:[estimate,verdict,memory.reason].filter(Boolean).join(' · ')};
}
function applyImage(root,memory,loaded){
  const label=root.querySelector('[data-fit-label]');
  if(loaded){root.dataset.fit='LOADED';if(label)label.textContent='Already loaded';return;}
  const line=imageLine(memory);root.dataset.fit=line.state;if(label)label.textContent=line.text;
}
function applySpeech(root,memory,loaded,pending){
  const label=root.querySelector('[data-fit-label]');
  if(loaded){root.dataset.fit='LOADED';if(label)label.textContent='Already loaded';return;}
  if(pending){root.dataset.fit='PENDING';if(label)label.textContent='Calculating RAM fit…';return;}
  const line=speechLine(memory);root.dataset.fit=line.state;if(label)label.textContent=line.text;
}
export function apply(root,memory,{loaded=false,pending=false,blocked=false,companion=false}={}) {
  if(root.dataset.imageModel)return applyImage(root,memory,loaded);
  if(root.dataset.speechModel)return applySpeech(root,memory,loaded,pending);
  const verdict=assessment(memory);root.dataset.fit=companion?'COMPANION':blocked?'BLOCKED':loaded?'LOADED':pending?'PENDING':verdict.state;
  const label=root.querySelector('[data-fit-label]');
  if(label)label.textContent=companion?'Vision projector':blocked?'Not a language model':loaded?'Already loaded':pending?'Calculating RAM fit…':verdict.label;
}
// Cancelled lists stop scheduling; at most two metadata reads are in flight.
export function estimates(active,parallel=2) {
  const queue=[];let running=0;
  function pump(){
    while(active()&&running<parallel&&queue.length){
      const task=queue.shift();running++;
      Promise.resolve().then(()=>active()?task():undefined).catch(()=>{}).finally(()=>{running--;pump();});
    }
    if(!active())queue.length=0;
  }
  return task=>{queue.push(task);pump();};
}

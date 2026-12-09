import {assessment} from './model-memory.js';
export function apply(root,memory,{loaded=false,pending=false,blocked=false,companion=false}={}) {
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

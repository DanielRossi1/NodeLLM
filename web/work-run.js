import * as native from './native.js';
import { onUserReset } from './api.js';
let run=null,client=null,admitting=false,generation=0;
// Local only: a run of the previous user is forgotten without a DELETE under the old key; polls then find no run and stop.
onUserReset(()=>{generation++;admitting=false;run=null;client=null;});
export const busy=()=>admitting||!!run&&!['COMPLETED','FAILED','CANCELLED'].includes(run.state);
export function clear(){generation++;admitting=false;if(run&&!['COMPLETED','FAILED','CANCELLED'].includes(run.state))client?.(`/api/tools/runs/${run.id}`,{method:'DELETE'}).catch(()=>{});run=null;client=null;}
// Stdout and stderr are shown apart when the run reports them; older results show their plain output.
// Every limit that cut the run is stated, so partial output is never mistaken for the whole result.
const LIMIT_NOTES=[['timedOut','Stopped: the time limit was reached.'],['truncated','Output was cut at the size limit.']];
function resultText(run){const r=run.result;if(!r)return run.error||'';const m=r.metadata||{};if(m.stdout===undefined&&m.stderr===undefined)return r.output||'';
 const shown=text=>text.replace(/\n$/,'');const parts=[m.stdout?`stdout:\n${shown(m.stdout)}`:'',m.stderr?`stderr:\n${shown(m.stderr)}`:'',...LIMIT_NOTES.filter(([key])=>m[key]).map(([,note])=>note)];return parts.filter(Boolean).join('\n\n')||'No output.';}
export function bind(root,request){
 let active=true,timer,shown=null;const output=root.querySelector('#work-output'),stop=root.querySelector('#work-stop'),allow=root.querySelector('#work-allow'),deny=root.querySelector('#work-deny');
 const terminal=()=>!run||['COMPLETED','FAILED','CANCELLED'].includes(run.state);
 // Each new run state (approval request, result) is brought into view: on phones it sits below the editor.
 function reveal(){if(!run||run.state===shown)return;shown=run.state;for(const element of [output,stop.parentElement])element?.scrollIntoView?.({block:'nearest'});}
 function paint(){if(!active)return;output.textContent=run?`${run.state}\n${resultText(run)}`:'Output appears here after Run file.';stop.hidden=terminal();allow.hidden=deny.hidden=run?.state!=='WAITING_APPROVAL'||!native.available();reveal();}
 async function poll(){clearTimeout(timer);if(!active||!run||!client)return;const id=run.id;try{const result=await client(`/api/tools/runs/${id}`);if(active&&run?.id===id){run=result;paint();}}catch(error){if(active)output.textContent=error.message;return;}if(active&&!terminal())timer=setTimeout(poll,400);}
 stop.onclick=async()=>{if(run)await client(`/api/tools/runs/${run.id}`,{method:'DELETE'});await poll();};
 for(const [button,accepted] of [[allow,true],[deny,false]])button.onclick=async()=>{button.disabled=true;try{await client(`/api/admin/tool-approvals/${run.id}`,{method:'POST',body:JSON.stringify({allow:accepted})});await poll();}catch(error){output.textContent=error.message;}finally{button.disabled=false;}};
 paint();if(run&&!terminal())poll();
 return {async start(path,code){
   if(busy())throw Error('Stop or wait for the current file run.');
 if(!/\.[A-Za-z0-9]+$/.test(path))throw Error('Run needs a file with a language extension that the node runs.');
   if(!code.trim()||new TextEncoder().encode(code).length>32768)throw Error('Run requires 1–32 KiB of code.');
   const captured=generation;admitting=true;
   try{
     const accepted=await request('/api/tools/runs',{method:'POST',body:JSON.stringify({tool:'code.run',arguments:{code,path}})}).catch(error=>{if(captured!==generation)return null;throw error;});
     // A run whose reply arrives after the user changed is cancelled with the credential captured at start. After sign-out the
     // guarded client refuses that DELETE, so the run then ends at the node's time limit: the failure is not shown to the new user.
     if(captured!==generation){if(accepted)request(`/api/tools/runs/${accepted.id}`,{method:'DELETE'}).catch(()=>{});return;}
     if(!accepted)return;
     client=request;run=accepted;paint();if(!terminal())timer=setTimeout(poll,100);
   }
   finally{if(captured===generation)admitting=false;}
 },dispose(){active=false;clearTimeout(timer);}};
}

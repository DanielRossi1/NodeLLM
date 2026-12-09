import vm from 'node:vm';
import {readFileSync} from 'node:fs';
import {resolve,basename} from 'node:path';
import {webcrypto} from 'node:crypto';
import {splitReasoning} from '../web/message-reasoning-split.js';
export async function runCase(kind,scenario){
const base=resolve(new URL('../web/',import.meta.url).pathname);
if(!['job','conversation'].includes(kind))throw Error('Fixture arguments');
const id='00000000-0000-4000-8000-000000000002',saved='00000000-0000-4000-8000-000000000001';
class Element{
 constructor(){this.children=[];this.style={};this.dataset={};this.value='';this.hidden=false;this.disabled=false;}
 append(e){e.parent=this;this.children.push(e);}get lastChild(){return this.children.at(-1);}
 remove(){this.parent.children.splice(this.parent.children.indexOf(this),1);}setAttribute(){}addEventListener(){}removeEventListener(){}
}
const controls=Object.fromEntries(['messages','welcome','send','stop-generation','chat-scroll','composer','prompt','history-toggle','message-actions-note'].map(n=>[n,new Element()]));
const document={querySelector:s=>s==='#composer [type=submit]'?controls.send:controls[s.slice(1)]||null,querySelectorAll:()=>[],createElement:()=>new Element(),visibilityState:'visible'};
const window={dispatchEvent(){},addEventListener(){},removeEventListener(){}},calls=[];let stored=[],phase='sending',reads=0,admitted=false,cancelled=false,release;
let prefillRecorded=false,lateSnapshot,writeFault=scenario==='save-after-attach',lostSave=false;
const json=(data,status=200)=>new Response(JSON.stringify(data),{status}),route=kind==='job'?'/api/jobs':'/api/conversations/runs';
async function fetch(path,options={}){
 const method=options.method||'GET';calls.push({path,method,key:options.headers?.Authorization});
 if(path==='/api/session')return json({userId:'synthetic'});
 if(path==='/api/profile')return json({historyEnabled:scenario!=='history-off'&&!(['saved-before-off','cancel-ack-lost'].includes(scenario)&&admitted)});
 if(path==='/api/chats'||path===`/api/chats/${saved}`){
  if(options.method){const rows=JSON.parse(options.body).messages;if(rows.some(m=>Object.hasOwn(m,'toolReasoningPrefilled')))prefillRecorded=true;
   if(scenario==='save-before-admit'&&rows.some(m=>m.admissionId))return json({code:'NO_SPACE',message:'Synthetic correlation save failure'},503);
   if(writeFault&&admitted)return json({code:'NO_SPACE',message:'Synthetic save failure'},503);stored=structuredClone(rows);if(scenario==='lost-save'&&admitted&&!lostSave){lostSave=true;throw Error('Synthetic save acknowledgement lost');}return json({id:saved});}
  return json({id:saved,title:'Synthetic',messages:structuredClone(stored)});
 }
 if(path===`/api/chats/${saved}/branches`)return json({branches:[]});
 if(path===route&&method==='POST'){
  if(scenario==='rejected')return json({code:'INVALID_INPUT',message:'Synthetic rejection'},400);
  admitted=true;if(scenario==='admission-unknown')throw Error('Synthetic POST response lost');return json({id});
 }
 if(path.startsWith('/api/admissions/')){
  if(scenario==='admission-unknown')throw Error('Synthetic receipt unavailable');return json({state:'ADMITTED',endpoint:route,id});
 }
 if(path===`${route}/${id}`){
  if(method==='DELETE'){if(scenario==='cancel-ack-lost')throw Error('Synthetic cancellation not confirmed');cancelled=true;return json({cancelled:true});}
  reads++;
  if(scenario==='missing'||scenario==='output-then-missing'&&reads>1)return json({code:'NOT_FOUND',message:'Synthetic missing request'},404);
  if(['cancelled-terminal','interrupted-terminal','failed-terminal'].includes(scenario))return json({state:scenario==='interrupted-terminal'?'INTERRUPTED':scenario==='failed-terminal'?'FAILED':'CANCELLED',output:'Partial output',reasoning:['Synthetic preserved reasoning'],events:[],outcome:{reason:'CANCELLED'}});
  if(phase==='reopen')return json({state:cancelled?'CANCELLED':'COMPLETED',output:cancelled?'Partial output':'Final output',events:[],outcome:{reason:cancelled?'CANCELLED':'STOP'}});
  if(scenario==='cancelled-terminal')return json({state:'CANCELLED',output:'Partial output',reasoning:['Synthetic preserved reasoning'],events:[],outcome:{reason:'CANCELLED'}});
  if(scenario==='terminal')return json({state:'COMPLETED',output:'Final output',events:[],outcome:{reason:'STOP'}});
  if(scenario==='server-error')return json({code:'UNAVAILABLE',message:'Synthetic status503'},503);
  if(scenario==='first-read'||scenario==='unauthorized'){
   if(scenario==='unauthorized')return json({code:'UNAUTHORIZED',message:'Synthetic revoked key'},401);throw new TypeError('Synthetic status read lost');
  }
  if(reads===1)return json({state:kind==='job'?'RUNNING':'GENERATING',output:'Partial output',reasoning:['Synthetic preserved reasoning'],events:[]});
  if(['stop-error','reset-error'].includes(scenario))return new Promise((_,reject)=>{release=()=>reject(new TypeError('Late synthetic transport error'));});
  throw new TypeError('Synthetic status read lost');
 }
 throw Error('Unexpected synthetic API '+path);
}
// Retries back off in seconds on the phone; the synthetic flow keeps the same order with every delay capped at 1 ms.
const context=vm.createContext({console,crypto:webcrypto,TextEncoder,TextDecoder,Response,Event,URL,AbortController,setTimeout:(callback,ms)=>setTimeout(callback,Math.min(ms??0,1)),clearTimeout,structuredClone,document,window,fetch});
const noop=()=>{},cleanup=()=>noop,stubs={
 'tool-controls.js':{bind:cleanup,resetSkills:()=>{},restoreSkills:()=>{},flush:async()=>{},chosen:()=>[],mode:()=>kind==='job'?[]:['web.search'],preferences:()=>({thinkingEffort:'low',rollingContext:true}),reasoningPrefilled:()=>false},
 'chat-draft.js':{bind:cleanup,clear:noop,request:()=>({}),pending:()=>false},
 'chat-attachments.js':{bind:cleanup,ready:()=>true,take:()=>[],reset:async()=>{},render:noop,pending:()=>false},
 'message-actions.js':{bind:cleanup,update:noop},'message-timeline.js':{bind:()=>null},
 'message-renderer.js':{update:noop,splitReasoning},'chat-continue.js':{bind:cleanup,update:noop},
};
const modules=new Map();
function load(file){
 if(modules.has(file))return modules.get(file);
 const stub=stubs[basename(file)];let module;
 if(stub)module=new vm.SyntheticModule(Object.keys(stub),function(){for(const [k,v]of Object.entries(stub))this.setExport(k,v);},{context,identifier:file});
 else{let source=readFileSync(file,'utf8');if(basename(file)==='chat.js')source+='\nexport const reviewState=()=>({messages,activeSession,submitting,opening});';module=new vm.SourceTextModule(source,{context,identifier:file});}
 modules.set(file,module);return module;
}
const chatModule=load(resolve(base,'chat.js'));await chatModule.link((name,parent)=>load(resolve(parent.identifier,'..',name)));await chatModule.evaluate();
const chat=chatModule.namespace,history=modules.get(resolve(base,'chat-history.js')).namespace,api=modules.get(resolve(base,'api.js')).namespace,recovery=modules.get(resolve(base,'chat-recovery.js')).namespace;
await api.connect('synthetic-old-key');chat.bind(noop);controls.prompt.value='Synthetic question';
const sending=controls.composer.onsubmit({preventDefault(){}});
if(['stop-error','reset-error'].includes(scenario)){
 for(let n=0;n<150&&!release;n++)await new Promise(r=>setTimeout(r,10));if(!release)throw Error('No held synthetic status read');
 if(scenario==='stop-error')await controls['stop-generation'].onclick();
 else{await chat.reset();lateSnapshot=JSON.stringify(stored);await api.connect('synthetic-new-key');}
 release();
}
await sending;
// The final history save runs in the background after busy clears: let it land before inspecting or reopening storage.
for(let n=0;n<50;n++)await new Promise(r=>setTimeout(r,0));
const after=chat.reviewState(),pending=recovery.pending(after.messages);
const result={kind,scenario,admissionPosts:calls.filter(c=>c.path===route&&c.method==='POST').length,deletes:calls.filter(c=>c.method==='DELETE').length,
 receiptGets:calls.filter(c=>c.path.startsWith('/api/admissions/')).length,nodeStillRunning:admitted&&!cancelled&&scenario!=='terminal'&&scenario!=='missing'&&!['cancelled-terminal','interrupted-terminal','failed-terminal'].includes(scenario),
 storedMessages:stored.length,livePending:!!pending,stopHidden:controls['stop-generation'].hidden,busy:chat.busy(),prefillRecorded,
 partialTextContains:after.messages.some(m=>m.text?.includes('Partial output')),
 reasoningKept:after.messages.some(m=>JSON.stringify(m.reasoning||[]).includes('Synthetic preserved reasoning')),
 partialKept:after.messages.some(m=>m.text==='Partial output'),reopenTextShown:after.messages.some(m=>m.type==='error'&&m.text.includes('Reopen the chat')),
 lateStoredBytesUnchanged:scenario!=='reset-error'||lateSnapshot===JSON.stringify(stored)};
if(['stop-error','transport','first-read','save-after-attach','unauthorized','missing','saved-before-off','server-error','lost-save','output-then-missing','cancel-ack-lost','cancelled-terminal','interrupted-terminal','failed-terminal'].includes(scenario)&&stored.length){
 phase='reopen';writeFault=false;const beforePosts=result.admissionPosts,beforeReads=reads;await chat.open(saved);
 for(let n=0;n<100&&chat.busy();n++)await new Promise(r=>setTimeout(r,10));
 result.reopenExtraReads=reads-beforeReads;result.reopenCompleted=stored.some(m=>m.text==='Final output'&&m.complete===true);result.reopenExtraPosts=calls.filter(c=>c.path===route&&c.method==='POST').length-beforePosts;
 result.receiptGetsAfterReopen=calls.filter(c=>c.path.startsWith('/api/admissions/')).length;
}
result.afterReopenTextContains=chat.reviewState().messages.some(m=>m.text?.includes('Partial output'));result.afterReopenReasoningKept=chat.reviewState().messages.some(m=>JSON.stringify(m.reasoning||[]).includes('Synthetic preserved reasoning'));result.afterReopenPending=!!recovery.pending(chat.reviewState().messages);result.calls=calls;await chat.reset();api.disconnect();return result;
}

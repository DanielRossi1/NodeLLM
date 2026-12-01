import assert from 'node:assert/strict';
import {bind,clear,busy} from '../web/work-run.js';
const fields=new Map();const root={querySelector:selector=>{if(!fields.has(selector))fields.set(selector,{textContent:'',hidden:false});return fields.get(selector);}};
let accepted,posts=0,cancelled=[],lastBody;const client=async(path,options={})=>{
 if(options.method==='POST'){posts++;lastBody=JSON.parse(options.body);return new Promise(resolve=>accepted=resolve);}
 if(options.method==='DELETE'){cancelled.push(path);return {};}
 return {id:'run',state:'COMPLETED',result:{output:'42'}};
};
const controller=bind(root,client),first=controller.start('src/main.js','print(42)');
assert(busy());await assert.rejects(controller.start('src/main.js','print(1)'),/Stop or wait/);assert.equal(posts,1);
assert.deepEqual(lastBody,{tool:'code.run',arguments:{code:'print(42)',path:'src/main.js'}},'Work sends the file path; the node chooses the language');
clear();accepted({id:'stale',state:'RUNNING'});await first;
assert.deepEqual(cancelled,['/api/tools/runs/stale'],'Late admission after logout is cancelled with the captured client');assert(!busy());
await assert.rejects(controller.start('README','text'),/language extension/);assert.equal(posts,1,'A file without an extension cannot submit');
await assert.rejects(controller.start('main.py','x'.repeat(32769)),/32 KiB/);assert.equal(posts,1);
controller.dispose();clear();
// Regression: on a phone the approval request and the result sit below the editor and were never shown.
const scrolled=[],visible=new Map(),actions={scrollIntoView:()=>scrolled.push('actions')};
const shownRoot={querySelector:selector=>{if(!visible.has(selector))visible.set(selector,{textContent:'',hidden:false,parentElement:actions,scrollIntoView:()=>scrolled.push(selector)});return visible.get(selector);}};
const pending=bind(shownRoot,async(path,options={})=>options.method==='POST'?{id:'r2',state:'WAITING_APPROVAL'}:{id:'r2',state:'WAITING_APPROVAL'});
assert.deepEqual(scrolled,[],'binding without a run must not scroll');await pending.start('src/main.js','print(42)');
assert.deepEqual(scrolled,['#work-output','actions'],'a new run state is scrolled into view');
pending.dispose();clear();// Result panel: stdout and stderr stay apart, and a run cut by a limit says so.
const outputs=new Map();const resultRoot={querySelector:selector=>{if(!outputs.has(selector))outputs.set(selector,{textContent:'',hidden:false,parentElement:null,scrollIntoView(){}});return outputs.get(selector);}};
const resultClient=metadata=>async(path,options={})=>options.method==='POST'?{id:'r4',state:'RUNNING'}:{id:'r4',state:'COMPLETED',result:{output:'',metadata}};
const shown=async metadata=>{const controller=bind(resultRoot,resultClient(metadata));await controller.start('main.lua','print(1)');await new Promise(done=>setTimeout(done,150));const text=outputs.get('#work-output').textContent;controller.dispose();clear();return text;};
assert.equal(await shown({stdout:'hello\n',stderr:'boom',timedOut:false,truncated:false}),'COMPLETED\nstdout:\nhello\n\nstderr:\nboom','stdout and stderr are labelled apart');
assert.match(await shown({stdout:'',stderr:'',timedOut:true,truncated:false}),/Stopped: the time limit was reached\.$/,'a timed-out run says so');
assert.equal(await shown({stdout:'a'.repeat(3),stderr:'',timedOut:false,truncated:true}),'COMPLETED\nstdout:\naaa\n\nOutput was cut at the size limit.','truncated output is marked as cut');
assert.equal(await shown({stdout:'',stderr:'',timedOut:false,truncated:false}),'COMPLETED\nNo output.','an empty run is not silent');
console.log('Work Run checks passed: single admission, explicit languages/size, captured-client cancellation after clear, no replay and visible run state');

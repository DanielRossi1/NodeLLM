// Model file writes in Work: offered only inside a project, bound to it, shown with an AI mark and a clear approval.
import assert from 'node:assert/strict';
class Node {
  constructor(tag='text'){this.tag=tag;this.value='';this.children=[];this.dataset={};this.attrs={};this.hidden=true;this.disabled=true;}
  set textContent(value){this.value=value;this.children=[];}
  get textContent(){return this.value+this.children.map(child=>typeof child==='string'?child:child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);} replaceChildren(...nodes){this.children=nodes;}
  setAttribute(key,value){this.attrs[key]=value;} contains(){return false;} focus(){} querySelector(){return new Node();}
  all(){return this.children.flatMap(child=>typeof child==='string'?[]:[child,...child.all()]);}
  querySelectorAll(selector){return selector==='[data-tool]'?[]:this.all().filter(child=>child.tag===selector);}
}
const fields=new Map(['composer-plus','composer-menu','tool-selection-note','chat-effort','chat-effort-value','chat-approvals','chat-approvals-value'].map(id=>[id,new Node()]));
globalThis.document={createElement:tag=>new Node(tag),querySelector:selector=>fields.get(selector.slice(1)),addEventListener(){},removeEventListener(){}};
globalThis.window={addEventListener(){},removeEventListener(){}};
let writable=true,readable=true,skillsOn=false;const posts=[];
globalThis.fetch=async(path,options={})=>{
  if(path==='/api/session')return new Response('{"userId":"first"}');
  if(path==='/api/profile')return new Response('{"thinkingEffort":"high","approvalMode":"ask"}');
  if(path==='/api/tools')return new Response(JSON.stringify({tools:[{id:'project.read_file',available:readable,ready:true,policy:readable?'ALLOW':'DENY'},{id:'project.list_files',available:readable,ready:true,policy:readable?'ALLOW':'DENY'},{id:'project.write_file',available:writable,ready:true,policy:writable?'ASK':'DENY'},{id:'project.edit_file',available:writable,ready:true,policy:writable?'ASK':'DENY'},{id:'project.delete_file',available:writable,ready:true,policy:writable?'ASK':'DENY'},{id:'skills.read',available:skillsOn,ready:true,policy:'ALLOW'}]}));
  if(path==='/api/capabilities')return new Response(JSON.stringify({models:[{tools:true}]}));
  if(path==='/api/conversations/runs'){posts.push(JSON.parse(options.body));return new Response('{"id":"run"}');}
  throw new Error(path);
};
const api=await import('../web/api.js'),context=await import('../web/work-context.js'),controls=await import('../web/tool-controls.js');
const {ConversationSession}=await import('../web/conversation-session.js');
await api.connect('test');const tick=()=>new Promise(resolve=>setImmediate(resolve));
let cleanup=controls.bind();await tick();await tick();
assert.deepEqual(controls.mode(),[],'normal chats never offer file writes');
context.select('work','project-a',true);assert.deepEqual(controls.mode(),['project.read_file','project.list_files','project.edit_file','project.write_file','project.delete_file'],'a Work project offers reading, editing, writing and deleting files without a toggle');
assert.deepEqual(controls.chosen(),['project.read_file','project.list_files','project.edit_file','project.write_file','project.delete_file'],'prompt presets keep the project tools too, so every Work conversation is bound to its tools');
await new ConversationSession(api.sessionClient()).submit({messages:[],tools:controls.mode()});
assert.equal(posts.at(-1).project,'project-a','the run is bound to the open project');assert.equal('chat' in posts.at(-1),false,'an unsaved chat sends no chat id for chat.search');
await new ConversationSession(api.sessionClient()).submit({messages:[],tools:['code.execute']});
assert.equal('project' in posts.at(-1),false,'no project is sent when the write tool is absent');
cleanup();writable=false;cleanup=controls.bind();await tick();await tick();
assert.deepEqual(controls.mode(),['project.read_file','project.list_files'],'a denied write never disables allowed reads, and the read-only listing stays');cleanup();
readable=false;writable=true;cleanup=controls.bind();await tick();await tick();assert.deepEqual(controls.mode(),['project.edit_file','project.write_file','project.delete_file'],'a denied read is not offered with an allowed write');cleanup();writable=false;cleanup=controls.bind();await tick();await tick();assert.deepEqual(controls.mode(),[]);cleanup();context.clear();
skillsOn=true;cleanup=controls.bind();await tick();await tick();
assert.deepEqual(controls.mode(),['skills.read'],'node skills are offered in every chat without a toggle');
assert.deepEqual(controls.chosen(),[],'automatic tools are not user choices, so prompt presets stay usable');cleanup();

globalThis.location={origin:'https://nodellm.local'}; // approvals are offered only to the phone master
const {render:card}=await import('../web/message-tool.js');
const record={toolRunId:'tool',toolDetails:{name:'project.write_file',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{path:'docs/fourier.md',content:'# Fourier',project:'project-a'}}};
const root=new Node();card(root,record,async()=>{});
assert.ok(root.textContent.includes('Write project file')&&root.textContent.includes('# Fourier'));
assert.ok(!root.textContent.includes('project-a'),'the server-bound project id is not shown as a model argument');
assert.ok(root.textContent.includes('Creates or replaces docs/fourier.md'),'approval names the file');
// Regression: Allow/Deny never reached the node because the server-bound project argument made the call look changed.
const approvals=[];let pendingArguments={path:'docs/fourier.md',content:'# Fourier',project:'project-a'};
const client=async(path,options={})=>{
  if(path==='/api/conversations/runs/run')return {id:'run',activeTool:'tool',state:'WAITING_APPROVAL'};
  if(path==='/api/tools/runs/tool')return {id:'tool',state:'WAITING_APPROVAL',tool:'project.write_file',arguments:pendingArguments};
  if(path==='/api/admin/tool-approvals/tool'){approvals.push(JSON.parse(options.body).allow);return {state:'QUEUED'};}
  throw new Error(path);
};
const expected={name:'project.write_file',arguments:{path:'docs/fourier.md',content:'# Fourier'}};
for(const allow of [true,false])await new ConversationSession(client,'run').approve('tool',allow,expected);
assert.deepEqual(approvals,[true,false],'Allow and Deny reach the node for a project write');
let pendingTool='project.edit_file';pendingArguments={path:'calc.py',old_text:'a',new_text:'b',project:'project-a'};
await new ConversationSession(async(path,options)=>path==='/api/tools/runs/tool'?{id:'tool',state:'WAITING_APPROVAL',tool:pendingTool,arguments:pendingArguments}:client(path,options),'run').approve('tool',true,{name:'project.edit_file',arguments:{path:'calc.py',old_text:'a',new_text:'b'}});
assert.deepEqual(approvals,[true,false,true],'an edit approval ignores the server-bound project too');pendingArguments={path:'docs/fourier.md',content:'# Fourier',project:'project-a'};
pendingArguments={...pendingArguments,content:'# Changed'};
await assert.rejects(new ConversationSession(client,'run').approve('tool',true,expected),/changed/,'a different file content is still refused');
pendingArguments={path:'docs/fourier.md',content:'# Fourier',project:'project-a',extra:'x'};
await assert.rejects(new ConversationSession(client,'run').approve('tool',true,expected),/changed/,'only the known server-bound argument is ignored');
// Regression: a Work conversation showed only "The model is generating a response…" for minutes.
const {liveText}=await import('../web/conversation-session.js');
assert.equal(liveText('<think>Plan the script'),'<think>Plan the script');
assert.equal(liveText('<think>a</think>\nSaving it now.\n<function name="project.write_file"><param name="path">a'),'<think>a</think>\nSaving it now.','a call being written is not shown');
assert.equal(liveText('<think>use <function> here'),'<think>use <function> here','markup inside reasoning stays visible');assert.equal(liveText(null),'');
const steps=[{id:'live',state:'RUNNING',activeJob:'job'},{id:'live',state:'COMPLETED',output:'Done'}];let jobReads=0;const jobTexts=['<think>Step 1','<think>Step 1 and step 2','<think>Step 1 and step 2 done'];
const live=new ConversationSession(async path=>{if(path==='/api/conversations/runs/live')return steps.shift();if(path==='/api/jobs/job'){const output=jobTexts[jobReads],state=jobReads<2?'RUNNING':'COMPLETED';jobReads++;return {state,output};}throw new Error(path);},'live');
const seen=[];live.read=async function(){const run=await this.client(`/api/conversations/runs/${this.id}`);this.done=run.state==='COMPLETED';return run;};
globalThis.setTimeout=(fn)=>{fn();return 0;};
const final=await live.follow(run=>seen.push(run.live??run.output));
assert.deepEqual(seen.slice(1),['<think>Step 1','<think>Step 1 and step 2','Done'],'partial reasoning grows, then the final answer replaces it');assert.equal(final.output,'Done');
console.log('Project tool UI checks passed: live reasoning/answer while working, offered only in Work projects, bound project, denied hidden, AI file mark, named approval and working Allow/Deny');
// Asking for permission and answering a question are different operations, including a master ASK policy.
let questionState='WAITING_APPROVAL',questionOpened=0;
const questionArguments={question:'Which format?',choices:'[Red, Green, Blue]'};
const questionClient=async(path,options={})=>{
 if(path==='/api/conversations/runs/question')return {id:'question',activeTool:'ask',state:questionState};
 if(path==='/api/tools/runs/ask')return {id:'ask',tool:'user.ask',state:'WAITING_APPROVAL',arguments:questionArguments};
 if(path==='/api/admin/tool-approvals/ask'){assert.deepEqual(JSON.parse(options.body),{allow:true});questionState='WAITING_USER';return {state:'WAITING_INPUT'};}
 throw Error(path);
};
const questionSession=new ConversationSession(questionClient,'question');questionSession.questions={open:async id=>{assert.equal(id,'ask');questionOpened++;}};
await questionSession.approve('ask',true,{name:'user.ask',arguments:questionArguments});assert.equal(questionOpened,0,'granting ASK permission does not submit an answer');
await questionSession.approve('ask',null,{name:'user.ask',arguments:questionArguments});assert.equal(questionOpened,1);
questionState='COMPLETED';await assert.rejects(questionSession.approve('ask',null,{name:'user.ask',arguments:questionArguments}),/no longer active/);
console.log('Question consent checks passed: ASK approval reaches the master; text input only opens for the live waiting request');
assert.equal(liveText('<tool_call><function=user.ask><parameter=question>Which?'),'', 'Qwen calls must not leak into the streamed answer');
assert.equal(liveText('<function name="user.ask"><param name="question">Which?'),'', 'Non-thinking MiniCPM calls must not leak into the answer');
assert.equal(liveText('```xml\n<tool_call>example\n```'),'```xml\n<tool_call>example\n```','Literal fenced examples stay visible');

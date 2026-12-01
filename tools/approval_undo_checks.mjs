// Regressions: server-bound arguments are stripped by name, Deny never runs the identity check,
// approval errors stay apart from the proposal, and Undo of a completed move uses the server-bound project.
import assert from 'node:assert/strict';
import {Node} from './diff_fixture.mjs';
globalThis.location={origin:'https://nodellm.local'};
Node.prototype.setAttribute=function(){}; // the file card marks its glyph as decorative

const posts=[];let view;
const client=async(path,options={})=>{
  if(path==='/api/conversations/runs/run')return {id:'run',activeTool:'tool',state:'WAITING_APPROVAL'};
  if(path==='/api/tools/runs/tool')return view;
  if(path==='/api/admin/tool-approvals/tool'){posts.push(JSON.parse(options.body).allow);return {state:'QUEUED'};}
  throw new Error(path);
};
const {ConversationSession}=await import('../web/conversation-session.js');
const session=()=>new ConversationSession(client,'run');
const deleteExpected={name:'project.delete_file',arguments:{path:'docs/old.md'}};
view={id:'tool',state:'WAITING_APPROVAL',tool:'project.delete_file',bound:['baseSha','project'],arguments:{path:'docs/old.md',project:'p1',baseSha:'abc'}};
await session().approve('tool',true,deleteExpected);
assert.deepEqual(posts,[true],'Allow with project and base token bound by the server reaches the node');
view={...view,arguments:{path:'docs/new.md',project:'p1',baseSha:'abc'}};
await assert.rejects(session().approve('tool',true,deleteExpected),/changed/,'Allow on a different path is still refused');
assert.deepEqual(posts,[true],'a refused Allow posts nothing');
await session().approve('tool',false,deleteExpected);
assert.deepEqual(posts,[true,false],'Deny on a changed call still reaches the node: the identity check is skipped');
view={id:'tool',state:'WAITING_APPROVAL',tool:'project.delete_file',arguments:{path:'docs/old.md',project:'p1'}};
await session().approve('tool',true,deleteExpected);
assert.deepEqual(posts,[true,false,true],'an older server without the bound list strips the legacy names');
const {render}=await import('../web/message-tool.js');
const waiting={toolRunId:'tool',approvalCall:{name:'project.move_file',arguments:{path:'a.md',to:'b.md'}},toolDetails:{name:'project.move_file',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{path:'a.md',to:'b.md'}}};
const root=new Node();let rejected=false;
render(root,waiting,async()=>{rejected=true;throw new Error('The call has changed: review its details before approving.');},false);
assert.ok(root.textContent.includes('a.md → b.md'),'a waiting move shows from and to');
await root.querySelectorAll('button')[1].onclick();
assert.ok(rejected);
const errorNode=root.all().find(node=>node.className==='tool-error'&&node.textContent.includes('changed'));
assert.ok(errorNode,'the error is a separate element');
assert.ok(root.textContent.includes('a.md → b.md'),'the path stays visible after an error');
const write={toolRunId:'w',approvalCall:{name:'project.write_file',arguments:{path:'c.md',content:'héllo'}},toolDetails:{name:'project.write_file',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{path:'c.md',content:'héllo'}}};
const writeRoot=new Node();render(writeRoot,write,async()=>{},false);
assert.ok(writeRoot.textContent.includes('New content: 6 bytes.'),'a write shows the size in bytes');
const moved={toolRunId:'m',approvalCall:{name:'project.move_file',arguments:{path:'a.md',to:'b.md'}},toolDetails:{name:'project.move_file',state:'COMPLETED',approval:'AUTHORIZED',output:'Moved',change:{version:3},bound:{project:'p1'},arguments:{path:'a.md',to:'b.md'}}};
const movedRoot=new Node();render(movedRoot,moved,async()=>{},false);
const undoButton=node=>node.tag==='button'&&node.textContent==='Undo this change';
assert.ok(movedRoot.all().some(undoButton),'a completed move without a project in the model call still offers Undo');
const unboundRoot=new Node();render(unboundRoot,{...moved,toolDetails:{...moved.toolDetails,bound:undefined}},async()=>{},false);
assert.equal(unboundRoot.all().some(undoButton),false,'without the bound project there is no Undo');
// The server's tool_start event carries the bound project; the history record keeps it for Undo without the model's call.
const {append}=await import('../web/tool-history.js');
const messages=[];
append(messages,{id:'run',state:'COMPLETED',events:[{type:'tool_start',createdAt:1,data:{runId:'m',call:{name:'project.move_file',arguments:{path:'a.md',to:'b.md'}},bound:{project:'p1'}}},{type:'tool_end',createdAt:2,data:{runId:'m',result:{output:'Moved',metadata:{version:3}}}}]});
assert.deepEqual(messages[0].toolDetails.bound,{project:'p1'},'the history record keeps the server-bound project');
assert.equal(messages[0].toolDetails.arguments.project,undefined,'the model arguments in the record do not gain the project');
console.log('Approval and undo checks passed: bound names stripped by name, Deny skips identity, errors kept apart from the path, Undo uses the bound project');

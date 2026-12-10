import assert from 'node:assert/strict';
import {append} from '../web/tool-history.js';
import {render} from '../web/message-tool.js';
import {snapshot,DETAIL_BYTES} from '../web/tool-display.js';
import {transportBytes} from '../web/message-budget.js';
import {expiryText} from '../web/tool-outcome.js';
class Node {
  constructor(tag='text',value=''){this.tag=tag;this.value=value;this.children=[];this.dataset={};}
  set textContent(value){this.value=value;this.children=[];}
  get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.children=[...nodes];}
  all(){return this.children.flatMap(child=>[child,...child.all()]);}
  querySelectorAll(selector){return this.all().filter(child=>child.tag===selector);}
}
globalThis.document={createElement:tag=>new Node(tag)};
globalThis.location={origin:'https://nodellm.local'};
const messages=[{type:'user',text:'Calculate'},{type:'assistant',text:'Pending',runId:'run'}];
const start={type:'tool_start',createdAt:1000,data:{runId:'tool',call:{name:'python.execute',arguments:{code:'print("<script>🚀</script>")'}}}};
const run={id:'run',state:'WAITING_APPROVAL',events:[start,{type:'tool_state',data:{runId:'tool',state:'WAITING_APPROVAL'}}]};
append(messages,run);const record=messages[1];assert.ok(!JSON.stringify(record).includes('approvalCall'));assert.equal(record.toolDetails.approval,'PENDING');assert.equal(record.complete,false);
append(messages,run);assert.equal(messages.length,3);assert.equal(messages[1],record);
let decision;const root=new Node();render(root,record,async(id,allow)=>{decision={id,allow};});
assert.equal(root.children[0].open,false);assert.ok(root.textContent.includes('without file or network access'));assert.ok(root.textContent.includes('<script>🚀</script>'));
assert.ok(root.all().every(node=>node.tag!=='script'));
{ // a tool with a consent text shows it, as text only, instead of the sandbox default
  const fetchRecord={type:'assistant',toolRunId:'f',toolDetails:{name:'web.fetch',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{url:'https://example.com/<b>'}}};
  const fetchRoot=new Node();render(fetchRoot,fetchRecord,async()=>{});
  assert.ok(fetchRoot.textContent.includes('Reads a public HTTPS page, without credentials'));assert.ok(!fetchRoot.textContent.includes('isolated sandbox'));
}
await root.querySelectorAll('button')[1].onclick();assert.deepEqual(decision,{id:'tool',allow:true});
const failed=new Node();render(failed,record,async()=>{throw Error('stale');});await failed.querySelectorAll('button')[0].onclick();assert.ok(failed.textContent.includes('stale'));assert.equal(failed.querySelectorAll('button')[0].disabled,false);
const saved=new Node();render(saved,record,null);assert.equal(saved.querySelectorAll('button').length,0);
globalThis.location={origin:'https://lan.test'};const remote=new Node();render(remote,record,()=>{throw Error('must not run');});assert.equal(remote.querySelectorAll('button').length,0);
run.state='COMPLETED';run.events.push({type:'tool_state',data:{runId:'tool',state:'COMPLETED'}},{type:'tool_end',createdAt:1300,data:{runId:'tool',result:{output:'42',sources:[{title:'Good',url:'https://example.com/page',snippet:'unused'},{title:'No',url:'javascript:alert(1)'},{title:'Credentials',url:'https://user:password@example.com'}]}}});
append(messages,run);assert.equal(messages[1],record);assert.equal(record.complete,true);assert.equal(record.toolDetails.output,'42');
const final=new Node();render(final,record,null,true);assert.equal(final.children[0].open,true);assert.equal(final.querySelectorAll('a').length,1);assert.equal(final.querySelectorAll('a')[0].rel,'noopener noreferrer');
assert.ok(final.textContent.includes('including wait time'));assert.ok(final.textContent.includes('allowed by the node'));
const interrupted=[{type:'assistant',runId:'run'}];append(interrupted,{...run,state:'CANCELLED',events:[start]});assert.equal(interrupted[0].toolDetails.state,'INTERRUPTED');assert.equal(interrupted[0].toolDetails.approval,'UNRESOLVED');
const huge=snapshot({name:'python.execute',arguments:{code:'\u0000🚀\\"'.repeat(6000)}},{output:'\u0000🚀\\"'.repeat(6000),sources:[{title:'Source',url:'https://example.com/'+'x'.repeat(3000)}]});
assert.ok(huge.truncated);assert.equal(huge.sources.length,0);assert.ok(new TextEncoder().encode(JSON.stringify(huge)).length<40000);assert.ok(!/[\uD800-\uDBFF]$/.test(huge.output));
// a card with every text field at its maximum must fit the node's saved-card limit (WorkspaceToolDetails.MAX_BYTES) and keep the metadata.
const full=snapshot({name:'code.run',arguments:{code:'<&>'.repeat(9000),language:'python'}},{output:'o'.repeat(40000),failed:true,stdout:'s'.repeat(40000),stderr:'e'.repeat(40000),metadata:{path:'fib.py',diff:'+x\n'.repeat(20000),beforeSha:'a'.repeat(64),afterSha:'b'.repeat(64),version:2},sources:[]});
assert.ok(transportBytes(full)<=DETAIL_BYTES,'card over the node limit');assert.equal(full.failed,true);assert.equal(full.change.path,'fib.py');assert.equal(full.change.diffTruncated,true);assert.equal(full.truncated,true);
assert.deepEqual(Object.keys(full.change).sort(),['afterSha','beforeSha','diff','diffTruncated','path','version']);
// the deadline sits with the Allow/Deny controls, which stay visible while the card is collapsed (tool_start carries it).
globalThis.location={origin:'https://nodellm.local'};
const deadline=Date.UTC(2026,10,25,12,30,0);const expected=expiryText(deadline);
assert.match(expected,/^Expires at \d\d:\d\d$/);
const waitingMessages=[{type:'assistant',runId:'run2'}];
append(waitingMessages,{id:'run2',state:'WAITING_APPROVAL',events:[{type:'tool_start',createdAt:2000,data:{runId:'wait',approvalExpiresAt:deadline,call:{name:'project.delete_file',arguments:{path:'old.md'}},bound:{project:'p'}}},{type:'tool_state',createdAt:2001,data:{runId:'wait',state:'WAITING_APPROVAL'}}]});
const waitingRoot=new Node();render(waitingRoot,waitingMessages[0],async()=>{});
assert.equal(waitingRoot.children[0].open,false);
const controls=waitingRoot.children.find(child=>child.className==='tool-approval');
assert.ok(controls&&controls.textContent.includes(expected),'approval controls show the deadline');
assert.equal(waitingRoot.children[0].textContent.includes(expected),false,'no duplicate deadline in the collapsed body');
// a guide read that failed on a guessed name and was then answered by a read of the real guide is one card, not two alarms.
const guideEvents=[{type:'tool_start',createdAt:3000,data:{runId:'bad',call:{name:'skills.read',arguments:{name:'science'}}}},{type:'tool_end',createdAt:3001,data:{runId:'bad',result:{failed:true,output:'Unknown skill: science. Available skills: charts.'}}},
  {type:'tool_start',createdAt:3002,data:{runId:'good',call:{name:'skills.read',arguments:{name:'Charts'}}}},{type:'tool_end',createdAt:3003,data:{runId:'good',result:{failed:false,output:'chart guide'}}}];
const guideMessages=[{type:'assistant',runId:'guide'}];
append(guideMessages,{id:'guide',state:'COMPLETED',events:guideEvents});
assert.deepEqual(guideMessages.filter(item=>item.type==='tool').map(item=>item.toolRunId),['good'],'the superseded failed read is not shown');
append(guideMessages,{id:'guide',state:'COMPLETED',events:guideEvents});
assert.equal(guideMessages.filter(item=>item.type==='tool').length,1,'a repeated pass does not bring the failed card back');
const unresolved=[{type:'assistant',runId:'open'}];
append(unresolved,{id:'open',state:'COMPLETED',events:[guideEvents[0],guideEvents[1]]});
assert.equal(unresolved.filter(item=>item.type==='tool').length,1,'a failed read with no successful read stays visible');
assert.equal(unresolved.find(item=>item.type==='tool').toolDetails.failed,true);
console.log('Tool cards passed: live updates, immutable record identity, inline native approval, legacy/archive/client inertness, literal arguments/output, safe links and bounded UTF-8 snapshots');

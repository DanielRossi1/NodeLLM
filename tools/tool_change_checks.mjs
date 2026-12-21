// File change cards: bounded metadata, undo version choice with 404 handling, approval proposals and error/run output.
import assert from 'node:assert/strict';
import {Node} from './diff_fixture.mjs';
import {changeMeta,appliedVersion,storedOps,previousVersion,undoChange,proposal} from '../web/tool-change.js';
import {changeSection,proposalSection} from '../web/tool-change-card.js';
import {render} from '../web/message-tool.js';
import {snapshot} from '../web/tool-display.js';
const byClass=(node,name)=>node.all().find(child=>child.className.includes(name));
const httpError=(status,message='HTTP error')=>Object.assign(new Error(message),{status});
const fakeClient=(routes)=>{const calls=[];const client=async(path,options={})=>{calls.push({path,body:options.body?JSON.parse(options.body):null});const route=routes[path.split('?')[0].replace(/\/[^/]*\/files\//,'/{id}/files/')]??routes[path];if(route instanceof Error)throw route;if(!route)throw httpError(404,'Not found');return typeof route==='function'?route(options):route;};return {client,calls};};
const meta=changeMeta({path:'a.md',version:3,beforeSha:'x'.repeat(200),afterSha:'b',diff:'+'.repeat(30000)});
assert.equal(changeMeta(null),null);assert.equal(changeMeta({path:'a',version:'3'}).version,null,'a non-integer version is not trusted');
assert.equal(meta.diffTruncated,true);assert.ok(new TextEncoder().encode(meta.diff).length<=24000);assert.equal(meta.beforeSha.length,80);
assert.equal(appliedVersion({version:4},'Saved x (1 bytes, version 2)'),4,'the structured version wins');
assert.equal(appliedVersion(null,'Saved a.md (9 bytes, version 2) in the project files.'),2,'the sentence is the fallback');assert.equal(appliedVersion(null,'Read only'),null);
assert.deepEqual(storedOps('project.edit_file',{old_text:'a',new_text:'b'}).map(op=>op.type),['del','add']);
assert.equal(storedOps('project.write_file',{content:Array.from({length:70},(_,i)=>`l${i}`).join('\n')}).at(-1).type,'hunk','long content previews are shortened with a marker');
assert.deepEqual(storedOps('project.write_file',{content:'a'},{diff:'@@ -1 +1 @@\n-a\n+b'}).map(op=>op.type),['hunk','del','add'],'the node diff is preferred');
assert.equal(previousVersion([{version:5},{version:4},{version:2}],4),2,'the newest version older than the applied one');
assert.equal(previousVersion([{version:5},{version:3}],5),3,'gaps in the history are skipped');
assert.equal(previousVersion([{version:1}],1),null,'a first version has nothing to restore');
let {client,calls}=fakeClient({'/api/projects/p%2F1/files/history?path=a%20b.md':{versions:[{version:3},{version:2},{version:1}]},'/api/projects/p%2F1/files/restore':{ok:true}});
assert.equal(await undoChange(client,'p/1','a b.md',3),2);
assert.deepEqual(calls.at(-1),{path:'/api/projects/p%2F1/files/restore',body:{path:'a b.md',version:2}},'restore asks for the version before the applied one');
({client,calls}=fakeClient({'/api/projects/p/files/history?path=a.md':httpError(404,'missing')}));
await assert.rejects(undoChange(client,'p','a.md',3),/Undo is not available/,'a 404 history is reported as unavailable');
assert.equal(calls.some(call=>call.path.includes('restore')),false,'nothing is restored without history');
({client,calls}=fakeClient({'/api/projects/p/files/history?path=a.md':{versions:[{version:1}]}}));
await assert.rejects(undoChange(client,'p','a.md',1),/no earlier version/);
const read=(content)=>({'/api/projects/p/files/read':{content,version:2}});
let proposed=await proposal(fakeClient(read('one\ntwo')).client,'project.write_file',{project:'p',path:'a.md',content:'one\nthree'});
assert.deepEqual(proposed.ops.map(op=>op.type),['eq','del','add'],'a write is compared with the current file');
proposed=await proposal(fakeClient({'/api/projects/p/files/read':httpError(404)}).client,'project.write_file',{project:'p',path:'new.md',content:'x'});
assert.deepEqual(proposed.ops.map(op=>op.type),['add'],'a missing file is a new file');
proposed=await proposal(fakeClient(read('a\nold\nb')).client,'project.edit_file',{project:'p',path:'a.md',old_text:'old',new_text:'new'});
assert.deepEqual(proposed.ops.map(op=>`${op.type}:${op.text}`),['eq:a','del:old','add:new','eq:b']);
assert.match((await proposal(fakeClient(read('x x')).client,'project.edit_file',{project:'p',path:'a.md',old_text:'x',new_text:'y'})).error,/more than once/);
assert.match((await proposal(fakeClient(read('x')).client,'project.edit_file',{project:'p',path:'a.md',old_text:'zz',new_text:'y'})).error,/not found/);
assert.match((await proposal(fakeClient({'/api/projects/p/files/read':httpError(500,'disk gone')}).client,'project.write_file',{project:'p',path:'a.md',content:''})).error,/Preview unavailable: disk gone/);
assert.match((await proposal(fakeClient({}).client,'project.delete_file',{project:'p',path:'a.md'})).note,/deleted/);
// Card behaviour: Undo calls the node and reports 404 in words; the approval waits for the proposal to settle.
({client,calls}=fakeClient({'/api/projects/p/files/history?path=a.md':{versions:[{version:2},{version:1}]},'/api/projects/p/files/restore':{ok:true}}));
const tool={name:'project.edit_file',state:'COMPLETED',output:'Edited a.md (version 2)',arguments:{project:'p',path:'a.md',old_text:'a',new_text:'b'},change:{version:2,diff:null}};
const card=changeSection(tool,tool.arguments,client);
const undo=byClass(card,'tool-undo');await undo.click();
assert.equal(undo.textContent,'Change undone');assert.equal(undo.disabled,true);assert.equal(byClass(card,'tool-duration').role,'status','the Undo result is announced');assert.ok(card.textContent.includes('a.md restored to version 1 as a new version.'));
const missing=changeSection(tool,tool.arguments,fakeClient({'/api/projects/p/files/history?path=a.md':httpError(404)}).client);
await byClass(missing,'tool-undo').click();assert.ok(missing.textContent.includes('Undo is not available'),'a 404 shows a plain explanation');
assert.equal(byClass(changeSection({...tool,state:'FAILED'},tool.arguments,client),'tool-undo'),undefined,'no Undo for a failed change');
let settled=0;const pending=proposalSection('project.write_file',{project:'p',path:'a.md',content:'# New'},fakeClient(read('# Old')).client,()=>settled++);
assert.ok(pending.textContent.includes('# New'),'the requested change is visible at once');
await new Promise(done=>setTimeout(done,0));assert.equal(settled,1);assert.ok(pending.textContent.includes('Compared with the file now'));
// Approval on the phone: Allow waits for the proposal (its settle callback is checked above); Deny is never blocked.
// The node request has no answer in Node, so the comparison itself is not awaited here.
globalThis.location={origin:'https://nodellm.local'};
const decisions=[];const waiting=new Node();
render(waiting,{toolRunId:'tool',approvalCall:{name:'project.edit_file',arguments:{project:'p',path:'a.md',old_text:'a',new_text:'b'}},toolDetails:{name:'project.edit_file',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{project:'p',path:'a.md'}}},async(id,allow)=>decisions.push(allow));
const buttons=waiting.all().filter(node=>node.dataset.toolApproval!==undefined);
assert.equal(buttons.find(node=>node.dataset.toolApproval==='true').disabled,true,'Allow waits for the proposal');
assert.equal(buttons.find(node=>node.dataset.toolApproval==='false').disabled,false,'Deny is available at once');
assert.ok(waiting.textContent.includes('Replaces one passage in a.md'));
// Regression: a refused decision re-enables the buttons, but Allow stays blocked while the proposal has not been shown.
const refusing=new Node();render(refusing,{toolRunId:'tool',approvalCall:{name:'project.edit_file',arguments:{project:'p',path:'a.md',old_text:'a',new_text:'b'}},toolDetails:{name:'project.edit_file',state:'WAITING_APPROVAL',approval:'PENDING',arguments:{project:'p',path:'a.md'}}},async()=>{throw new Error('Node busy');});
const refusingButtons=refusing.all().filter(node=>node.dataset.toolApproval!==undefined);
await refusingButtons.find(node=>node.dataset.toolApproval==='false').click();
assert.equal(refusingButtons.find(node=>node.dataset.toolApproval==='false').disabled,false,'Deny is available again after a refused decision');
assert.equal(refusingButtons.find(node=>node.dataset.toolApproval==='true').disabled,true,'Allow stays blocked until the proposal is shown');
globalThis.location={origin:'https://lan.test'};
// Error and run output: real error text, stdout and stderr apart, long output behind "Show more".
const failed=new Node();render(failed,{toolDetails:snapshot({name:'project.read_file',arguments:{path:'x',project:'p'}},{output:'Path is outside the project.',failed:true})},null);
assert.ok(failed.textContent.includes('Error'),'failures are labelled');assert.ok(failed.textContent.includes('Path is outside the project.'),'the real error text is shown');assert.ok(!failed.textContent.includes('Tool failed.'));
const run=new Node();render(run,{toolDetails:snapshot({name:'python.execute',arguments:{code:'print(1)'}},{output:'combined',metadata:{stdout:'out-text',stderr:'err-text'}})},null);
assert.ok(run.textContent.includes('Standard output')&&run.textContent.includes('out-text')&&run.textContent.includes('Standard error')&&run.textContent.includes('err-text'));
const big='0123456789'.repeat(200);const long=new Node();render(long,{toolDetails:snapshot({name:'python.execute',arguments:{code:'x'}},{output:big})},null);
const more=byClass(long,'tool-more');assert.equal(more.textContent,'Show more');assert.ok(!long.textContent.includes(big),'long output starts shortened');
more.click();assert.ok(long.textContent.includes(big),'show more reveals the bounded output');assert.equal(more.textContent,'Show less');
console.log('Tool change checks passed: bounded metadata, undo version choice with 404 handling, proposals against the current file, live Undo, error text and separate stdout/stderr');
// The unanswered native request keeps its 10-second timer alive in Node; the checks are complete at this point.
process.exit(0);

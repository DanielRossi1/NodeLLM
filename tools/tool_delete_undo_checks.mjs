// Undo on a delete card: restores the newest kept text; a file now at the path blocks it with a stated reason.
import assert from 'node:assert/strict';
import {Node} from './diff_fixture.mjs';
import {changeSection} from '../web/tool-change-card.js';
import {undoDelete} from '../web/tool-change.js';
const httpError=(status,message='HTTP error')=>Object.assign(new Error(message),{status});
const tick=()=>new Promise(done=>setTimeout(done,0));
const byClass=(node,name)=>node.all().find(child=>child.className.includes(name));
// Routes are keyed by the full path with its query; a function receives the request options.
function fakeClient(routes){
  const calls=[];
  const client=async(path,options={})=>{
    const body=options.body?JSON.parse(options.body):null;calls.push({path,method:options.method||'GET',body});
    const route=routes[path];if(route instanceof Error)throw route;if(route===undefined)throw httpError(404,'Not found');
    return typeof route==='function'?route(options):route;
  };
  return {client,calls};
}
const base='/api/projects/p/files';
const tool={name:'project.delete_file',state:'COMPLETED',output:'Deleted a.md from the project files. Its last text stays in the file history.',arguments:{project:'p',path:'a.md'},change:{path:'a.md',diff:null}};
const restored=()=>({ok:true});

// Nothing now at the path: Undo restores the newest kept version as a new version.
let {client,calls}=fakeClient({[`${base}/read`]:httpError(404,'missing'),[`${base}/history?path=a.md`]:{versions:[{version:2},{version:4}]},[`${base}/restore`]:restored});
let card=changeSection(tool,tool.arguments,client);
await tick();
let undo=byClass(card,'tool-undo');
assert.equal(undo.textContent,'Undo this deletion','a delete card offers the deletion undo');
assert.equal(undo.disabled,false,'enabled when no file is at the path');
await undo.click();await tick();
assert.deepEqual(calls.at(-1),{path:`${base}/restore`,method:'POST',body:{path:'a.md',version:4}},'the newest kept version is restored');
assert.equal(undo.textContent,'Deletion undone');assert.equal(undo.disabled,true);
assert.ok(card.textContent.includes('a.md restored to version 4 as a new version.'));

// A newer file at the path: the card says why before any click, and undoDelete refuses without restoring.
({client,calls}=fakeClient({[`${base}/read`]:{content:'new',version:1},[`${base}/history?path=a.md`]:{versions:[{version:2}]},[`${base}/restore`]:restored}));
card=changeSection(tool,tool.arguments,client);await tick();
undo=byClass(card,'tool-undo');
assert.equal(undo.disabled,true,'Undo is disabled while a file exists at the path');
assert.ok(card.textContent.includes('A file exists at a.md now'),'the reason is shown');
await assert.rejects(undoDelete(client,'p','a.md'),/A file exists at a\.md now/);
assert.equal(calls.some(call=>call.path.endsWith('/restore')),false,'nothing is restored over a newer file');

// Old node without history: Undo says so in words and restores nothing.
({client,calls}=fakeClient({[`${base}/read`]:httpError(404),[`${base}/history?path=a.md`]:httpError(404,'missing')}));
card=changeSection(tool,tool.arguments,client);await tick();
await byClass(card,'tool-undo').click();await tick();
assert.ok(card.textContent.includes('Undo is not available for this file on this node.'));
assert.equal(calls.some(call=>call.path.endsWith('/restore')),false);

// A failed deletion has nothing to undo.
assert.equal(byClass(changeSection({...tool,state:'FAILED'},tool.arguments,client),'tool-undo'),undefined,'no Undo for a failed deletion');
console.log('Delete undo checks passed: newest kept text restored, a newer file at the path blocks with a reason, old nodes and failed deletions handled');
process.exit(0);

// The node's per-turn reasoning decision (reasoningPrefilled) decides the split; capabilities are only a fallback.
import assert from 'node:assert/strict';
import {splitReasoning} from '../web/message-reasoning-split.js';
import {attach} from '../web/admission.js';
import {JobSession} from '../web/job-session.js';
import {update} from '../web/message-renderer.js';

class Node {
  constructor(tag='text',text=''){this.tag=tag;this.value=text;this.children=[];this.dataset={};this.style={};this.attributes={};}
  set textContent(value){this.value=String(value);this.children=[];}
  get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(...nodes){this.value='';this.children=nodes;}
  querySelector(selector){return this.all().find(child=>child.className===selector.slice(1)) || null;}
  all(){return this.children.flatMap(child=>[child,...child.all()]);}
}
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>new Node('text',text)};
const render=message=>{const root=new Node('div');update(root,{createdAt:0,...message});return root;};

// 1. Flag false: a streaming, incomplete ordinary answer is answer text, never a collapsed reasoning block.
const streamed = splitReasoning('Ciao! Come posso aiutarti oggi', false, false);
assert.equal(streamed.answer, 'Ciao! Come posso aiutarti oggi');
assert.equal(streamed.reasoning, null);
let root = render({type:'assistant', text:'Ciao! Come posso aiutarti oggi', complete:false, reasoningPrefilled:false, outputStarted:true});
assert.equal(root.querySelector('.reasoning'), null, 'no reasoning block when the node says the turn does not reason');
assert.equal(root.querySelector('.answer').textContent, 'Ciao! Come posso aiutarti oggi');

// 2. Flag true: the same incomplete text is reasoning until the closing marker arrives.
const reasoning = splitReasoning('Plan the steps', true, false);
assert.equal(reasoning.reasoning, 'Plan the steps');
assert.equal(reasoning.answer, '');
root = render({type:'assistant', text:'Plan the steps', complete:false, reasoningPrefilled:true, outputStarted:true});
assert.ok(root.querySelector('.reasoning'), 'reasoning block when the node opened one');

// 3. Attach copies the node decision onto the message, for jobs and for Work runs; a missing decision keeps the fallback.
const jobAnswer = {reasoningPrefilled:true, admissionId:'a'.repeat(36), admissionKind:'job'};
attach({id:'job-1', reasoningPrefilled:false}, jobAnswer, 'job');
assert.equal(jobAnswer.reasoningPrefilled, false, 'job decision overrides the capability fallback');
assert.equal(jobAnswer.jobId, 'job-1');
const runAnswer = {toolReasoningPrefilled:false, reasoningPrefilled:true};
attach({id:'run-1', reasoningPrefilled:true}, runAnswer, 'conversation');
assert.equal(runAnswer.toolReasoningPrefilled, true, 'run decision goes to the tool-message flag');
assert.equal(runAnswer.runId, 'run-1');
const legacy = {reasoningPrefilled:true};
attach({id:'job-2'}, legacy, 'job');
assert.equal(legacy.reasoningPrefilled, true, 'without a node decision the stored value stays');

// 4. The job start reply carries the decision into the session that attaches it.
const client = async (url, options) => {
  assert.equal(url, '/api/jobs'); assert.equal(options.method, 'POST');
  return {id:'job-3', state:'QUEUED', reasoningPrefilled:false};
};
const session = new JobSession(client);
await session.submit({messages:[{role:'user', content:'Ciao'}]});
assert.equal(session.id, 'job-3');
assert.equal(session.reasoningPrefilled, false, 'submit keeps the node decision');
console.log('reasoning flag checks passed: split with node flag, attach copies decision, job start reply');

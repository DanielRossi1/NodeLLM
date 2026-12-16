import assert from 'node:assert/strict';
import {prepare} from '../web/chat-context.js';
import {update} from '../web/message-renderer.js';
import {splitReasoning} from '../web/message-reasoning-split.js';
class Node{
  constructor(tag){this.tag=tag;this.dataset={};this.children=[];this.style={};}
  append(...children){this.children.push(...children);}
  replaceChildren(){this.children=[];this.value='';}
  set textContent(value){this.value=String(value);this.children=[];}
  get textContent(){return(this.value||'')+this.children.map(node=>node.textContent).join('');}
  querySelector(selector){return this.children.find(node=>node.className===selector.slice(1))||null;}
}
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>{const node=new Node('text');node.textContent=text;return node;}};
const id='12345678-1234-1234-1234-123456789abc',base={type:'assistant',jobId:id,jobState:'INTERRUPTED',complete:false,outputStarted:true};
const root=new Node('div');update(root,{...base,text:'Only unfinished thought',reasoningPrefilled:true});
assert.ok(root.querySelector('.reasoning').textContent.includes('Reasoning interrupted'),'A terminal job must not label its reasoning as still running');
assert.ok(!root.querySelector('.reasoning').textContent.includes('in corso'));
const users=[{type:'user',text:'Count'},{type:'user',text:'Continue'}];
const messages=[users[0],{...base,text:'1\n2\n3',reasoningPrefilled:false},users[1]];
assert.deepEqual(prepare(messages,{}).body.messages.map(message=>message.content),['Count','1\n2\n3','Continue'],'A visible partial final answer supports explicit continuation');
for(const jobState of ['QUEUED','RUNNING'])assert.deepEqual(prepare([users[0],{...messages[1],jobState},users[1]],{}).body.messages.map(message=>message.content),['Count','Continue']);
const privateOnly={...base,text:'Private unfinished thought',reasoningPrefilled:true};
assert.deepEqual(prepare([users[0],privateOnly,users[1]],{}).body.messages.map(message=>message.content),['Count','Continue'],'An interrupted unfinished reasoning prefix never becomes context');
const withFinal={...base,text:'Private</think>Actual partial',reasoningPrefilled:true};
assert.deepEqual(prepare([users[0],withFinal,users[1]],{}).body.messages.map(message=>message.content),['Count','Actual partial','Continue']);
assert.equal(splitReasoning('Thought only',true,true,'CANCELLED').answer,'');
assert.equal(splitReasoning('Ordinary final',true,true,'STOP').answer,'Ordinary final','Existing completed-answer fallback stays compatible');
console.log('Interrupted context checks passed: terminal reasoning label, explicit continuation sees only partial final text, pending/unfinished reasoning excluded, completed fallback unchanged');

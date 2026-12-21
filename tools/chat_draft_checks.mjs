import assert from 'node:assert/strict';
import * as draft from '../web/chat-draft.js';
class Element {
  constructor(tag){this.tag=tag;this.children=[];this.style={};this.value='';this.scrollHeight=44;this.listeners={};}
  append(...nodes){this.children.push(...nodes);}
  replaceChildren(){this.children=[];}
  addEventListener(type,listener){this.listeners[type]=listener;}
  removeEventListener(type){delete this.listeners[type];}
  focus(){this.focused=true;}
  set textContent(value){this.text=String(value);this.children=[];}
  get textContent(){return (this.text||'')+this.children.map(child=>child.textContent).join('');}
}
let input=new Element('textarea'),cue=new Element('div');
globalThis.document={createElement:tag=>new Element(tag),querySelector:selector=>selector==='#prompt'?input:cue};
let events=new Map();globalThis.window={addEventListener:(type,fn)=>events.set(type,fn),removeEventListener:type=>events.delete(type)};
const id='12345678-1234-1234-1234-123456789abc',calls=[];
const saved={id,title:'<img src=x>',parameters:{temperature:0.3,maximumTokens:64,thinkingEffort:'high',seed:0}};
let busy=false,navigations=0,confirmed=0;
const options={client:async path=>{calls.push(path);return saved;},busy:()=>busy,navigate:()=>{navigations++;},confirmReplace:()=>{confirmed++;return true;}};
let cleanup=draft.bind();
await draft.receive({text:'<script>alert(1)</script>',presetId:id},options);
assert.equal(input.value,'<script>alert(1)</script>');assert.equal(input.focused,true);
assert.deepEqual(calls,[`/api/prompts/${id}`]);assert.equal(navigations,1);
assert.deepEqual(draft.request([]),{preset:id,presetVersion:1});assert.ok(cue.textContent.includes('<img src=x>'));
assert.ok(cue.textContent.includes('Seed: 0')&&cue.textContent.includes('Thinking effort: High'));
assert.ok(cue.children.every(child=>!['script','img'].includes(child.tag)));
assert.throws(()=>draft.request(['python.execute']),/not yet available/);
input.value+=' edited';input.listeners.input();cleanup();
input=new Element('textarea');cue=new Element('div');cleanup=draft.bind();
assert.equal(input.value,'<script>alert(1)</script> edited');assert.deepEqual(draft.request([]),{preset:id,presetVersion:1});
cue.children[1].onclick();assert.deepEqual(draft.request([]),{});assert.equal(cue.hidden,true);assert.ok(input.value.endsWith('edited'));
assert.equal(await draft.receive({text:'plain',presetId:null},{...options,confirmReplace:()=>false}),false);
assert.ok(input.value.endsWith('edited'));assert.equal(navigations,1);
await draft.receive({text:'plain',presetId:null},options);assert.equal(confirmed,1);assert.equal(input.value,'plain');
assert.deepEqual(draft.request(['python.execute']),{});assert.equal(calls.length,1,'Plain prompts do not read a preset');
busy=true;await assert.rejects(()=>draft.receive({text:'busy',presetId:id},options),/Wait/);busy=false;
assert.equal(calls.length,1,'Busy state prevents even the preset read');
for(const detail of [{text:'',presetId:null},{text:'x'.repeat(8001)},{text:'NUL\0'},{text:'x',presetId:'../../foreign'},{text:1}])await assert.rejects(()=>draft.receive(detail,options),/invalid/);
let resolve;
const waiting=draft.receive({text:'Late',presetId:id},{...options,client:()=>new Promise(done=>{resolve=done;})});
input.value='New draft';input.listeners.input();resolve(saved);await assert.rejects(()=>waiting,/draft has changed/);assert.equal(input.value,'New draft');
const identityChange=draft.receive({text:'Old identity',presetId:id},{...options,client:()=>new Promise(done=>{resolve=done;})});
draft.clear();resolve(saved);await assert.rejects(()=>identityChange,/draft has changed/);assert.equal(input.value,'');
const busyWhileReading=draft.receive({text:'Pending',presetId:id},{...options,client:()=>new Promise(done=>{resolve=done;})});
busy=true;resolve(saved);await assert.rejects(()=>busyWhileReading,/Wait/);busy=false;
await assert.rejects(()=>draft.receive({text:'Bad record',presetId:id},{...options,client:async()=>({...saved,id:'foreign'})}),/available/);
await assert.rejects(()=>draft.receive({text:'Deleted',presetId:id},{...options,client:async()=>{throw Error('Prompt not found');}}),/not found/);
let reported=[];const uninstall=draft.install({connected:()=>false,client:()=>options.client,busy:options.busy,navigate:options.navigate,report:text=>reported.push(text),confirmReplace:options.confirmReplace});
assert.equal(window.nodellmDraftReady,true);events.get('nodellm:use-prompt')({detail:{text:'No login',presetId:id}});assert.equal(reported.length,1);assert.equal(input.value,'');uninstall();assert.equal(window.nodellmDraftReady,false);assert.equal(events.size,0);
await draft.receive({text:'Once',presetId:id},options);assert.deepEqual(draft.request([]),{preset:id,presetVersion:1});draft.clear();assert.deepEqual(draft.request([]),{});
cleanup();draft.clear();
console.log('Draft checks passed: literal unsent draft, visible removable one-shot preset, navigation, busy/late/identity guards and tools rejection');
for(const version of [null,0,-1,1.5,9007199254740992,'1'])await assert.rejects(()=>draft.receive({text:'Bad version',presetId:id},{...options,client:async()=>({...saved,version})}),/preset version/);
await draft.receive({text:'Versioned',presetId:id},{...options,client:async()=>({...saved,version:42})});assert.deepEqual(draft.request([]),{preset:id,presetVersion:42});draft.clear();
console.log('Draft version checks passed: exact safe integer or legacy absence, pinned displayed version');
// Regression: loading a saved prompt turns the composer's round button from microphone into Send.
{
  const previous=globalThis.document;
  const send=new Element('button'),stop=new Element('button'),mic=new Element('button'),box=new Element('form'),field=new Element('textarea');
  box.dataset={};send.hidden=true;stop.hidden=true;mic.hidden=false;
  const found={'#composer [type=submit]':send,'#stop-generation':stop,'#dictate':mic,'#composer':box,'#prompt':field};
  globalThis.document={createElement:tag=>new Element(tag),querySelector:selector=>found[selector]??new Element('div')};
  const off=draft.bind();
  await draft.receive({text:'Use this prompt',presetId:null},{client:async()=>null,busy:()=>false,navigate:()=>{},confirmReplace:()=>true});
  assert.equal(field.value,'Use this prompt');assert.equal(send.hidden,false,'Send is shown after a prompt is loaded');assert.equal(mic.hidden,true,'the microphone is hidden');
  draft.clear();assert.equal(mic.hidden,false,'clearing the draft restores the microphone');assert.equal(send.hidden,true);
  off();globalThis.document=previous;
}

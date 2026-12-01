import assert from 'node:assert/strict';
import {controller,dismissed} from '../web/user-question.js';
class Element{
 constructor(tag){this.tag=tag;this.children=[];this.value='';this.attrs={};}
 append(...items){for(const child of items){child.parent=this;this.children.push(child);}}
 remove(){this.parent.children=this.parent.children.filter(child=>child!==this);}
 setAttribute(key,value){this.attrs[key]=value;}
 all(){return this.children.flatMap(child=>[child,...child.all()]);}
 querySelectorAll(selector){return this.all().filter(child=>selector.split(',').includes(child.tag));}
 querySelector(selector){return this.querySelectorAll(selector)[0];}
 get parentElement(){return this.parent??null;}
 get isConnected(){return this.tag==='body'||Boolean(this.parent?.isConnected);}
 get hidden(){return false;}
 showModal(){this.open=true;}close(){this.open=false;}focus(){this.focused=true;}
}
const body=new Element('body');globalThis.document={createElement:tag=>new Element(tag),body};
const calls=[],question={tool:'user.ask',state:'WAITING_INPUT',arguments:{question:'Choose <script>unsafe()</script>',choices:'["Short","Detailed","Example"]'}};
let active=true;
const client=async(path,options)=>{calls.push([path,options]);return structuredClone(question);};
const ui=controller(client,()=>active);
await ui.open('one');assert.equal(body.children.length,1);
let form=body.all().find(node=>node.tag==='form');
assert.equal(form.querySelector('h2').textContent,question.arguments.question);
assert.equal(form.querySelectorAll('input').length,3);assert.equal(calls.filter(([,options])=>options).length,0);
await form.onsubmit({preventDefault(){}});assert.equal(calls.filter(([,options])=>options).length,0,'No implicit/default answer');
const radio=form.querySelectorAll('input')[1];radio.onchange();
await form.onsubmit({preventDefault(){}});
assert.equal(calls.at(-1)[0],'/api/tools/runs/one/answer');assert.deepEqual(JSON.parse(calls.at(-1)[1].body),{answer:'Detailed'});
assert.equal(body.children.length,0);
question.arguments.choices='[Red, Green, Blue]';question.questionChoices=['Red','Green','Blue'];
await ui.open('two');form=body.all().find(node=>node.tag==='form');
assert.equal(form.querySelectorAll('input').length,3,'Server-normalized choices render even when the model uses relaxed array syntax');
form.querySelector('input').onchange();const free=form.querySelector('textarea');free.value='A custom answer';free.oninput();
await form.onsubmit({preventDefault(){}});assert.equal(JSON.parse(calls.at(-1)[1].body).answer,'A custom answer');
await ui.open('three');const count=calls.length;assert.equal(dismissed('three'),false);body.all().find(node=>node.textContent==='Not now').onclick();assert.equal(calls.length,count);assert.equal(dismissed('three'),true,'Not now marks the card as dismissed');
active=false;await ui.open('ignored');assert.equal(calls.length,count);ui.dispose();
let resolve;const late=controller(()=>new Promise(done=>resolve=done),()=>true);
const pending=late.open('late');late.dispose();resolve(question);await pending;assert.equal(body.children.length,0,'A late response cannot reopen a question after logout/disposal');
console.log('Question UI passed: three literal options, free text, explicit submit only, dismiss, inactive and late-session guards');

// A transient fetch must not permanently suppress the three-choice question.
const flush=async()=>{for(let i=0;i<8;i++)await Promise.resolve();};
let retries=0;const recovering=controller(async()=>{if(++retries===1)throw Error('temporary network failure');return question;},()=>true);
const clock=Date.now;let now=10000;Date.now=()=>now;
try {
 recovering.update({state:'WAITING_USER',activeTool:'retry'});await flush();now+=2000;
 recovering.update({state:'WAITING_USER',activeTool:'retry'});await flush();
 assert.equal(body.children.length,1,'A transient read failure must reopen the live 3+1 question');
 assert.equal(retries,2);recovering.dispose();
} finally {Date.now=clock;recovering.dispose();}
let release;const stale=controller(()=>new Promise(done=>release=done),()=>true);
const obsolete=stale.open('obsolete');stale.update({state:'COMPLETED'});release(question);await obsolete;
assert.equal(body.children.length,0,'A completed run cannot reopen an old pending question');stale.dispose();
console.log('Question recovery passed: retry transient read and discard completed-run responses');

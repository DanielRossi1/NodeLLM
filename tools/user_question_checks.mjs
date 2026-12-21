import assert from 'node:assert/strict';
import {controller} from '../web/user-question.js';
import {render} from '../web/message-tool.js';
import {finish} from '../web/chat-recovery.js';
import {ConversationSession} from '../web/conversation-session.js';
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
 insertBefore(node,reference){node.parent=this;this.children.splice(this.children.indexOf(reference),0,node);}
 showModal(){this.open=true;this.modal=true;}show(){this.open=true;this.modal=false;}close(){this.open=false;}focus(){this.focused=true;}
}
const body=new Element('body');globalThis.document={createElement:tag=>new Element(tag),body,querySelector:()=>null};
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
await ui.open('three');const count=calls.length;
await body.all().find(node=>node.textContent==='Not now').onclick();
assert.equal(calls.at(-1)[0],'/api/tools/runs/three','Not now is an explicit skip sent to the node');assert.equal(calls.at(-1)[1].method,'DELETE');
assert.equal(calls.length,count+1,'Not now sends exactly one request');assert.equal(body.children.length,0,'Not now closes the card');
ui.update({state:'WAITING_USER',activeTool:'three'});await Promise.resolve();await Promise.resolve();
assert.equal(body.children.length,0,'A skipped question is not reopened while the node still reports it');
active=false;await ui.open('ignored');assert.equal(calls.length,count+1,'An inactive session opens nothing');ui.dispose();
let resolve;const late=controller(()=>new Promise(done=>resolve=done),()=>true);
const pending=late.open('late');late.dispose();resolve(question);await pending;assert.equal(body.children.length,0,'A late response cannot reopen a question after logout/disposal');
// Escape is the same explicit skip as Not now: a closed native dialog must never leave the turn waiting silently.
const escapeUi=controller(client,()=>true);await escapeUi.open('escape');form=body.all().find(node=>node.tag==='form');
const dialogNode=body.all().find(node=>node.tag==='dialog');await dialogNode.oncancel({preventDefault(){}});
assert.equal(calls.at(-1)[0],'/api/tools/runs/escape');assert.equal(calls.at(-1)[1].method,'DELETE');escapeUi.dispose();
// A failed skip keeps the card and tells the person why.
const failing=controller(async(path,options)=>{if(options?.method==='DELETE')throw Error('Skip refused');return structuredClone(question);},()=>true);
await failing.open('refused');await body.all().find(node=>node.textContent==='Not now').onclick();
assert.equal(body.children.length,1,'A refused skip keeps the question open');
assert.equal(body.all().find(node=>node.className==='error small').textContent,'Skip refused');
assert.equal(body.all().find(node=>node.textContent==='Not now').disabled,false,'Controls are enabled again after a refused skip');
failing.dispose();body.children.length=0;
// A skipped question reads as skipped in the chat card; a waiting one reads as waiting.
const cardLabel=(run)=>{const card=new Element('div');render(card,{toolRunId:'reopen',toolDetails:{name:'user.ask',state:run.state,approval:'AUTHORIZED',output:run.output??'',arguments:{question:'Pick one',choices:'["a","b","c"]'}}},null);return card.all().find(node=>node.className==='tool-state')?.textContent;};
assert.equal(cardLabel({state:'WAITING_INPUT'}),'Waiting for your answer');
assert.equal(cardLabel({state:'CANCELLED',output:'Tool cancelled, denied or expired: no result is available.'}),'Not answered');
console.log('Question UI passed: three literal options, free text, explicit submit only, skip, inactive and late-session guards');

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

// A pending question only waits for the person: the session says so, and the turn ends normally once the node finishes it.
const sequence=[{id:'c1',state:'WAITING_USER',activeTool:'q1'},{id:'c1',state:'RUNNING',activeTool:null},{id:'c1',state:'COMPLETED',output:'Done'}];
const waiting=new ConversationSession(async path=>path.startsWith('/api/tools/runs/')?structuredClone(question):structuredClone(sequence.shift()),'c1');
const seen=[];await waiting.follow(run=>seen.push([run.state,waiting.waitingForUser]),()=>true);
assert.deepEqual(seen,[['WAITING_USER',true],['RUNNING',false],['COMPLETED',false]],'Only a WAITING_USER run marks the session as waiting for the person');
assert.equal(waiting.waitingForUser,false);
// Stop during a pending question with nothing written: no bubble and no notice (the stopped run is not an empty reply or an error).
const answer={type:'assistant',text:'',runId:'c2',complete:false,outputStarted:false};const messages=[answer];
finish(messages,answer,{state:'CANCELLED',output:'',error:''});
assert.deepEqual(messages,[],'An empty stop leaves nothing to show');
console.log('Question skip and pending-session checks passed');
// The card sits beside the composer in the chat column, is not modal (the page stays usable), and Escape skips it.
{
 const chatColumn=new Element('section'),composerNode=new Element('form');chatColumn.append(composerNode);body.append(chatColumn);
 document.querySelector=selector=>selector==='#composer'?composerNode:null;
 const beside=controller(client,()=>true);const bodyBefore=body.children.length;
 await beside.open('beside');
 const card=chatColumn.children.find(node=>node.tag==='dialog');
 assert.ok(card,'The card is inserted into the chat column');
 assert.equal(chatColumn.children.indexOf(card),0,'The card comes before the composer');
 assert.equal(card.modal,false,'The card is not modal, so the header, drawer and tabs stay tappable');
 assert.equal(body.children.length,bodyBefore,'The card is not moved to body');
 const sent=calls.length;await card.onkeydown({key:'Escape',preventDefault(){}});
 assert.equal(calls.length,sent+1,'Escape sends exactly one skip');
 assert.equal(calls.at(-1)[0],'/api/tools/runs/beside');assert.equal(calls.at(-1)[1].method,'DELETE');
 beside.dispose();document.querySelector=()=>null;
}
console.log('Question placement passed: inline and non-modal beside the composer, Escape skips once');
// The card always shows the free-text field and at most three suggestions, whatever count the node sent.
for(const [sent,shown] of [[[],0],[['A'],1],[['A','B'],2],[['A','B','C','D','E'],3]]){
 const odd=controller(async()=>({tool:'user.ask',state:'WAITING_INPUT',arguments:{question:'Which?',choices:'[]'},questionChoices:sent}),()=>true);
 await odd.open('odd');const card=body.all().filter(node=>node.tag==='form').at(-1);
 assert.equal(card.querySelectorAll('input').length,shown,`${sent.length} suggestions sent`);
 assert.ok(card.querySelector('textarea'),'free text is always shown');odd.dispose();
}
console.log('Question card passed: free text beside zero to three suggestions');

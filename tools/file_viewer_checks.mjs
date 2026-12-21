// File viewer and list: read first, explicit create/edit/save, conflicts, delete, Escape, and file cards in the conversation.
import assert from 'node:assert/strict';
import { resetUserState } from '../web/api.js';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.dataset={};this.attrs={};this.listeners={};this.value='';this.ownText='';this.hidden=false;this.parent=null;}
  set textContent(value){this.ownText=String(value);this.children=[];} get textContent(){return this.ownText+this.children.map(c=>c.textContent).join('');}
  set id(value){this.attrs.id=value;} get id(){return this.attrs.id;}
  append(...nodes){for(const node of nodes){const child=typeof node==='string'?Object.assign(new Node('#text'),{ownText:node}):node;child.parent=this;this.children.push(child);}}
  replaceChildren(...nodes){this.children=[];this.append(...nodes);} remove(){if(this.parent)this.parent.children=this.parent.children.filter(c=>c!==this);this.parent=null;}
  setAttribute(key,value){this.attrs[key]=String(value);} getAttribute(key){return this.attrs[key];}
  addEventListener(type,fn){this.listeners[type]=fn;} focus(){document.activeElement=this;}
  showModal(){this.open=true;} close(value){this.open=false;this.returnValue=value;this.listeners.close?.();}
  all(){return this.children.flatMap(c=>[c,...c.all()]);}
  querySelector(selector){return this.querySelectorAll(selector)[0]||null;}
  querySelectorAll(selector){return this.all().filter(n=>selector.startsWith('#')?n.id===selector.slice(1):selector.startsWith('.')?String(n.className).split(' ').includes(selector.slice(1)):n.tag===selector);}
}
const body=new Node('body');
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>Object.assign(new Node('#text'),{ownText:String(text)}),body,activeElement:null,querySelector:selector=>body.querySelector(selector)};
const confirms=[];globalThis.window={confirm:message=>{confirms.push(message);return true;},dispatchEvent:event=>events.push(event),addEventListener(){}};
globalThis.CustomEvent=class{constructor(type,init){this.type=type;this.detail=init.detail;}};const events=[];
globalThis.location={origin:'https://lan.test'};
const viewer=await import('../web/file-viewer.js'),list=await import('../web/work-files.js');
const files=new Map([['src/main.py',{content:'print(42)',version:3}]]),writes=[];let conflict=false,changed=0;
const client=async(path,{body:text}={})=>{const data=JSON.parse(text||'{}');
  if(path.endsWith('/files/read'))return {path:data.path,...files.get(data.path)};
  if(path.endsWith('/files/write')){if(conflict)throw Object.assign(Error('changed'),{status:409});writes.push(data);files.set(data.path,{content:data.content,version:data.expectedVersion+1});return {version:data.expectedVersion+1};}
  if(path.endsWith('/files/delete')){files.delete(data.path);return {deleted:true};}
  throw Error(path);};
const project={id:'p',files:[{path:'src/main.py',createdBy:'model',bytes:9}]},options={notify(){},ask:async()=>{},changed:()=>changed++};
const view=()=>body.querySelector('#file-viewer'),find=label=>view().all().find(n=>n.tag==='button'&&n.textContent===label);

await viewer.open(project,'src/main.py',client,options);
assert.equal(view().querySelector('.file-viewer-source').textContent,'print(42)','existing files open read-only');
assert.ok(view().textContent.includes('Python, version 3, created by AI'));assert.equal(document.activeElement.attrs['aria-label'],'Close file');
assert.ok(find('Run')&&!view().querySelector('#work-code'),'runnable files offer Run, no editor until Edit');
assert.equal(view().querySelector('.file-viewer-run').hidden,true,'no run placeholder before Run');
find('Edit').onclick();const area=view().querySelector('#work-code');assert.equal(area.value,'print(42)');
area.value='print(43)';area.oninput();assert.ok(viewer.dirty());
conflict=true;await find('Save').onclick();assert.ok(view().textContent.includes('changed elsewhere'),'a 409 explains how to recover');assert.equal(writes.length,0);
conflict=false;await find('Save').onclick();assert.deepEqual(writes.at(-1),{path:'src/main.py',content:'print(43)',expectedVersion:3});
assert.ok(!viewer.dirty()&&view().querySelector('.file-viewer-source').textContent==='print(43)'&&changed===1,'saving returns to reading and refreshes the list');
view().listeners.keydown({key:'Escape',preventDefault(){}});assert.equal(view(),null,'Escape closes the viewer');

// Regression: an untouched new file asked to discard changes; creating needs an explicit button.
await viewer.open(project,null,client,{...options,newPath:'docs/notes.md'});assert.ok(!viewer.dirty());assert.ok(find('Create file'));
find('Cancel').onclick();assert.equal(view(),null);assert.equal(confirms.length,0,'cancelling an untouched new file asks nothing');
await viewer.open(project,null,client,{...options,newPath:'docs/notes.md'});const draft=view().querySelector('#work-code');draft.value='# Notes';draft.oninput();
await find('Create file').onclick();assert.equal(files.get('docs/notes.md').version,1);
assert.ok(view().querySelector('.answer'),'Markdown files are shown formatted');
const menu=view().querySelector('.file-viewer-menu');const deleting=menu.all().find(n=>n.textContent==='Delete file').onclick();body.querySelector('#app-confirm-ok').onclick();await deleting;
assert.ok(!files.has('docs/notes.md')&&view()===null&&body.querySelector('#app-confirm-text').textContent==='Delete docs/notes.md?');viewer.clear();

const panel=new Node('section'),opened=[],created=[];
list.render(panel,[{path:'b.js',bytes:2048},{path:'docs/a.md',createdBy:'model',bytes:10}],{open:path=>opened.push(path),create:path=>created.push(path)});
const cards=panel.querySelectorAll('.file-card');assert.deepEqual(cards.map(c=>c.dataset.projectPath),['docs/a.md','b.js'],'folders first, then files');
assert.ok(cards[0].textContent.includes('AI')&&cards[0].textContent.includes('Created by AI')&&!cards[1].textContent.includes('AI'));assert.ok(cards[1].textContent.includes('2 KB'));
cards[0].onclick();const form=panel.querySelector('#work-new-file'),input=panel.querySelector('#work-path');
input.value='b.js';form.onsubmit({preventDefault(){}});input.value=' new.py ';form.onsubmit({preventDefault(){}});
assert.deepEqual(opened,['docs/a.md','b.js']);assert.deepEqual(created,['new.py'],'an existing path opens it, a new one starts it');
const empty=new Node('section');list.render(empty,[],{open(){},create(){}});assert.ok(empty.textContent.includes('Ask in a conversation'));

const {render:tool}=await import('../web/message-tool.js');const chat=new Node('div');
tool(chat,{toolDetails:{name:'project.write_file',state:'COMPLETED',arguments:{path:'fourier.md',content:'#'},output:'Saved fourier.md (619 bytes, version 1) in the project files.'}},null);
const fileCard=chat.querySelector('.file-card');assert.ok(fileCard&&fileCard.textContent.includes('Markdown, created by AI'),'a completed write is shown as the file');
fileCard.onclick();assert.equal(events.at(-1).type,'nodellm:open-file');assert.equal(events.at(-1).detail.path,'fourier.md');
console.log('File viewer checks passed: read-first viewer, explicit create/edit/save, 409, delete, Escape, Markdown, file list and conversation file cards');

// Late network completions must never overwrite another file or discard edits made during Save.
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
let pending=deferred();const delayedRead=()=>pending.promise;
const first=viewer.open(project,'old.py',delayedRead,options);
await viewer.open(project,null,client,{...options,newPath:'new.py'});
pending.resolve({path:'old.py',content:'old',version:1});await first;
assert.ok(view().textContent.includes('new.py')&&!view().textContent.includes('old.py'));
viewer.clear();pending=deferred();const abandoned=viewer.open(project,'old.py',delayedRead,options);viewer.clear();
pending.resolve({path:'old.py',content:'old',version:1});await abandoned;assert.equal(view(),null);
const delayedWrite=async(path,args)=>path.endsWith('/files/write')?pending.promise:client(path,args);
await viewer.open(project,'src/main.py',delayedWrite,options);find('Edit').onclick();let editing=view().querySelector('#work-code');
editing.value='snapshot';editing.oninput();pending=deferred();const saving=find('Save').onclick();
editing.value='newer';editing.oninput();pending.resolve({version:5});await saving;
assert.equal(view().querySelector('#work-code').value,'newer');assert.ok(viewer.dirty());
pending=deferred();const lateSave=find('Save').onclick();viewer.clear();
await viewer.open(project,null,client,{...options,newPath:'unrelated.py'});pending.resolve({version:6});await lateSave;
assert.ok(view().textContent.includes('unrelated.py'));assert.equal(view().querySelector('#work-code').value,'');
viewer.clear();console.log('File viewer race checks passed: stale open, clear, late save and newer edits preserved');

// Project memory is a reviewable draft; opening it never writes or submits a conversation.
const memoryPanel=new Node('section'),memoryCreates=[];
list.render(memoryPanel,[{path:'docs/AGENTS.md',bytes:10}],{open(){throw Error('unexpected read');},create:(...args)=>memoryCreates.push(args)});
const memoryButton=memoryPanel.all().find(n=>n.tag==='button'&&n.textContent==='Create project memory');
assert.ok(memoryButton,'a nested AGENTS.md does not hide root memory creation');memoryButton.onclick();
assert.deepEqual(memoryCreates,[['AGENTS.md',list.memoryTemplate]]);
assert.deepEqual(list.memoryTemplate.match(/^## .+$/gm),['## Preferences','## Conventions','## Decisions','## Commands']);
const existingMemory=new Node('section');let memoryOpened=null;
list.render(existingMemory,[{path:'AGENTS.md',createdBy:'model',bytes:20},{path:'docs/AGENTS.md',bytes:10}],{open:path=>memoryOpened=path,create(){throw Error('duplicate creation');}});
assert.ok(!existingMemory.all().some(n=>n.tag==='button'&&n.textContent==='Create project memory'));
const memoryCards=['AGENTS.md','docs/AGENTS.md'].map(path=>existingMemory.querySelectorAll('.file-card').find(card=>card.dataset.projectPath===path));
assert.ok(memoryCards[0].textContent.includes('Project memory')&&memoryCards[0].textContent.includes('AI'));
assert.ok(!memoryCards[1].textContent.includes('Project memory'));memoryCards[0].onclick();assert.equal(memoryOpened,'AGENTS.md');
const beforeMemoryWrites=writes.length;
await viewer.open(project,null,client,{...options,newPath:'AGENTS.md',initialContent:list.memoryTemplate});
assert.equal(writes.length,beforeMemoryWrites,'opening the memory draft performs no write');
assert.equal(view().querySelector('#work-code').value,list.memoryTemplate);assert.equal(document.activeElement.id,'work-code');
assert.ok(!viewer.dirty());find('Cancel').onclick();assert.equal(writes.length,beforeMemoryWrites);
await viewer.open(project,null,client,{...options,newPath:'AGENTS.md',initialContent:list.memoryTemplate});
const memoryArea=view().querySelector('#work-code');memoryArea.value+='\nOwned preference\n';memoryArea.oninput();
conflict=true;await find('Create file').onclick();assert.equal(writes.length,beforeMemoryWrites);
assert.equal(view().querySelector('#work-code').value,memoryArea.value,'a concurrent creation never discards the draft');
assert.ok(view().textContent.includes('changed elsewhere'));conflict=false;await find('Create file').onclick();
assert.deepEqual(writes.at(-1),{path:'AGENTS.md',content:memoryArea.value,expectedVersion:0});viewer.clear();
// A template is ignored for existing files, so their latest content is always read from the project.
await viewer.open(project,'src/main.py',client,{...options,initialContent:'DO NOT OVERWRITE'});
assert.equal(view().querySelector('.file-viewer-source').textContent,'print(43)');viewer.clear();
console.log('Project memory UI checks passed: root-only label, model origin, template draft, focus, explicit version-zero creation, cancel, conflict and existing content preserved');

// Run follows the node's language list: .lua and .sql run when offered, Markdown never runs, and an unreachable node falls back to JavaScript and Python.
const sandbox=await import('../web/sandbox-languages.js');
const runFiles=new Map([['work/main.lua',{content:'print(1)',version:1}],['db/init.sql',{content:'select 1;',version:1}],['notes.md',{content:'# Notes',version:1}],['main.py',{content:'print(2)',version:1}]]);
let offered=null;
const runClient=async(path,{body:text}={})=>{if(path==='/api/sandbox/languages'){if(!offered)throw Error('offline');return {languages:offered};}
  if(path.endsWith('/files/read'))return {path:JSON.parse(text).path,...runFiles.get(JSON.parse(text).path)};throw Error(path);};
const runProject={id:'p',files:[]},runOptions={notify(){},ask:async()=>{},changed(){}};
const runButton=()=>view().querySelector('#work-run');
offered=[{id:'javascript',label:'JavaScript',runtime:'QuickJS',extensions:['js']},{id:'python',label:'Python',runtime:'MicroPython',extensions:['py']},
  {id:'lua',label:'Lua',runtime:'Lua 5.4.9',extensions:['lua']},{id:'sql',label:'SQL',runtime:'SQLite',extensions:['sql']}];
resetUserState();
await viewer.open(runProject,'work/main.lua',runClient,runOptions);
assert.ok(runButton(),'a .lua file offered by the node has Run');assert.equal(runButton().title,'Run Lua in the sandbox','Run names the language');
assert.equal(view().querySelector('.file-viewer-run').hidden,true,'no output panel until Run');viewer.clear();
await viewer.open(runProject,'db/init.sql',runClient,runOptions);assert.equal(runButton()?.title,'Run SQL in the sandbox','.sql runs as SQL');viewer.clear();
await viewer.open(runProject,'notes.md',runClient,runOptions);assert.equal(runButton(),null,'Markdown never offers Run');viewer.clear();
resetUserState();offered=null;
await viewer.open(runProject,'work/main.lua',runClient,runOptions);assert.equal(runButton(),null,'an unreachable node does not offer Lua');viewer.clear();
await viewer.open(runProject,'main.py',runClient,runOptions);assert.equal(runButton()?.title,'Run Python in the sandbox','fallback keeps Python');viewer.clear();
// Review: the viewer is modal, so the page behind it is inert while it is open and released on close; dialogs stay interactive.
{ const page = new Node('main'), confirmHost = Object.assign(new Node('dialog'), { tagName: 'DIALOG' }); body.append(page, confirmHost);
  await viewer.open(runProject,'main.py',runClient,runOptions);
  assert.equal(page.inert, true, 'the page behind the open viewer is inert');
  assert.notEqual(confirmHost.inert, true, 'a dialog is never made inert');
  assert.notEqual(view().inert, true, 'the viewer itself is interactive');
  viewer.clear(); assert.equal(page.inert, false, 'closing the viewer releases the page'); }
console.log('File viewer run gating checks passed: server-listed languages, Markdown never runs, fallback when the node is unreachable');

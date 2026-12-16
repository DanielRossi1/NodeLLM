import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import {bind} from '../web/history-title.js';
class Element {
 constructor(){this.value='';this.disabled=false;this.textContent='';this.isConnected=true;this.open=false;}
 focus(){document.activeElement=this;}select(){this.selected=true;}
 showModal(){this.open=true;}close(){this.open=false;}
}
const dialog=new Element(),input=new Element(),save=new Element(),status=new Element(),cancel=new Element(),form=new Element(),anchor=new Element();
const parts={'input':input,'[type=submit]':save,'[data-title-status]':status,'[data-title-cancel]':cancel,'form':form};dialog.querySelector=s=>parts[s];
globalThis.document={activeElement:null,querySelector:()=>dialog};globalThis.window={};
let user='anna',failure=0,resolveRename=null,resolveActor=null;const calls=[];
globalThis.fetch=async(path,options)=>{
 calls.push({path,method:options.method,key:options.headers.Authorization,body:options.body?JSON.parse(options.body):null});
 if(path==='/api/session')return new Response(JSON.stringify({userId:user,role:'USER'}));
 throw Error(path);
};
await api.connect('anna-key');const changes=[];
const controller=bind(result=>changes.push(result));
const client=async(path,options)=>{
 calls.push({path,method:options?.method,body:options?.body?JSON.parse(options.body):null});
 if(path==='/api/session'){if(resolveActor)return new Promise(resolve=>{resolveActor.resolve=resolve;});return {userId:'anna',role:'USER'};}
 if(failure)throw Object.assign(Error('Rejected'),{status:failure});
 if(resolveRename)return new Promise(resolve=>{resolveRename.resolve=resolve;});
 return {id:'owned',title:JSON.parse(options.body).title,titleVersion:3};
};
const item={id:'owned',title:'Original',titleVersion:2};const tick=()=>new Promise(resolve=>setImmediate(resolve));
await controller.open(item,client,anchor);assert.equal(input.value,'Original');assert.ok(input.selected && dialog.open && !save.disabled);
cancel.onclick();assert.equal(dialog.open,false);assert.equal(document.activeElement,anchor);assert.equal(calls.filter(c=>c.method==='POST').length,0);
await controller.open(item,client,anchor);input.value=' <img> 🚀 ';await form.onsubmit({preventDefault(){}});
assert.deepEqual(calls.filter(c=>c.method==='POST').at(-1),{path:'/api/chats/owned/title',method:'POST',body:{title:'<img> 🚀',expectedTitleVersion:2}});
assert.equal(changes.length,1);assert.equal(dialog.open,false);
await controller.open(item,client,anchor);failure=409;input.value='Conflict';await form.onsubmit({preventDefault(){}});
assert.ok(dialog.open && status.textContent.includes('title has changed'));assert.equal(changes.length,1);failure=0;controller.cancel();
await controller.open(item,client,anchor);user='bruno';await api.connect('bruno-key');const before=calls.filter(c=>c.method==='POST').length;input.value='Wrong owner';await form.onsubmit({preventDefault(){}});
assert.equal(calls.filter(c=>c.method==='POST').length,before,'A rename never reaches another user');assert.equal(dialog.open,false,'A user change closes the rename at once');controller.cancel();
user='anna';await api.connect('anna-key');resolveActor={};const pending=controller.open(item,client,anchor);await tick();controller.cancel();resolveActor.resolve({userId:'anna',role:'USER'});await pending;assert.equal(dialog.open,false);resolveActor=null;
await controller.open(item,client,anchor);resolveRename={};input.value='Late commit';const sending=form.onsubmit({preventDefault(){}});await tick();controller.cancel();resolveRename.resolve({id:'owned',title:'Late commit'});await sending;assert.equal(changes.length,1);resolveRename=null;
await controller.open(item,client,anchor);input.value='\n';await form.onsubmit({preventDefault(){}});assert.ok(status.textContent.includes('Enter'));input.value='a\nb';await form.onsubmit({preventDefault(){}});assert.ok(status.textContent.includes('single-line'));
dialog.onkeydown({key:'Escape',preventDefault(){},stopPropagation(){}});assert.equal(dialog.open,false);assert.equal(document.activeElement,anchor);api.disconnect();
console.log('History title UI checks passed: explicit save only, literal Unicode, expected title version, 409, owner switch, late session/commit, validation/cancel/Escape/focus and no generation');

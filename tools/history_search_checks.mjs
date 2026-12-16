import assert from 'node:assert/strict';
import {select} from '../web/history-search.js';
const data=[{id:'new',familyId:'a',title:'Caffè 🚀',archived:false},{id:'old',familyId:'a',title:'Old title',archived:false},{id:'b',title:'Archivio café',archived:true},{id:'c',title:'<img src=x>',archived:false}];
assert.deepEqual(select(data,false,' CAFFE ').map(x=>x.id),['new']);
assert.deepEqual(select(data,false,'🚀').map(x=>x.id),['new']);
assert.deepEqual(select(data,true,'CAFÉ').map(x=>x.id),['b']);
assert.deepEqual(select(data,false,'old'),[],'Only the latest family title is shown/searched');
assert.deepEqual(select(data,false,'').map(x=>x.id),['new','c']);
assert.deepEqual(select(data,false,'.*'),[],'Query is literal, not a regular expression');
assert.deepEqual(select(data,false,'<img').map(x=>x.id),['c']);
const handlers=new Map(),nodes=new Map();
class Element {
 constructor(tag='button'){this.tag=tag;this.children=[];this.dataset={};this.style={};this.value='';this.hidden=false;this.textContent='';this.isConnected=true;this.attrs={};this.classList={add(){},remove(){}};}
 replaceChildren(){this.children=[];}append(child){this.children.push(child);}prepend(child){this.children.unshift(child);}contains(item){return this===item||this.children.includes(item);}
 setAttribute(key,value){this.attrs[key]=value;}focus(){document.activeElement=this;}
 querySelector(selector){return this.querySelectorAll(selector)[0];}
 querySelectorAll(selector){if(selector.includes('input'))return controls;return this.children;}
 getBoundingClientRect(){return {left:10,bottom:20};}
}
for(const id of ['history-heading','history-filter','history-drawer','drawer-backdrop','history-toggle','history-menu','history-close','new-chat','history-search','history-list','history-status'])nodes.set(id,new Element(id==='history-search'?'input':'button'));
const field=id=>nodes.get(id),recent=new Element(),archived=new Element();recent.dataset.historyFilter='recent';archived.dataset.historyFilter='archived';field('history-menu').hidden=true;
let controls=[field('history-close'),field('new-chat'),field('history-search'),recent,archived];
globalThis.document={activeElement:null,querySelector:s=>field(s.slice(1)),querySelectorAll:s=>s==='[data-history-filter]'?[recent,archived]:[],createElement:tag=>new Element(tag),createElementNS:(_namespace,tag)=>new Element(tag),addEventListener:(name,fn)=>handlers.set(name,fn)};
globalThis.window={addEventListener(){},dispatchEvent(){}};globalThis.innerWidth=400;globalThis.innerHeight=800;
const api=await import('../web/api.js');const drawer=await import('../web/history-drawer.js');const calls=[];let pending=[];
globalThis.fetch=async(path,options)=>{calls.push([path,options]);if(path==='/api/session')return new Response('{}');if(path==='/api/projects')return new Response('{"projects":[]}');return new Promise(resolve=>pending.push(resolve));};
const tick=()=>new Promise(r=>setImmediate(r)),reply=items=>pending.shift()(new Response(JSON.stringify({chats:items})));
await api.connect('anna');const view=drawer.bind(()=>{},()=>{},message=>{throw Error(message);});
view.open();await tick();field('history-search').value='caffe';field('history-search').oninput();assert.equal(field('history-status').textContent,'Loading…');reply(data);await tick();
assert.deepEqual(field('history-list').children.map(x=>x.textContent),['Caffè 🚀']);
const requests=calls.length;field('history-search').value='<img';field('history-search').oninput();assert.equal(calls.length,requests,'Typing debounces body search; it does not fetch full chats synchronously');assert.equal(field('history-list').children[0].textContent,'<img src=x>');assert.ok(field('history-list').children[0].children.every(child=>child.tag==='svg'),'Titles remain literal text: only the kind icon is a child element');
field('history-search').value='missing';field('history-search').oninput();assert.equal(field('history-status').textContent,'No matching chats.');
field('history-search').value='cafe';field('history-search').oninput();archived.onclick();await tick();reply(data);await tick();assert.deepEqual(field('history-list').children.map(x=>x.textContent),['Archivio café']);
view.close();view.open();await tick();const stale=pending.shift();view.close();await api.connect('bruno');view.open();await tick();stale(new Response(JSON.stringify({chats:data})));await tick();assert.equal(field('history-list').children.length,0,'Late old identity data is never shown');reply([{id:'fresh',title:'Bruno',archived:true}]);await tick();assert.equal(field('history-list').children[0].textContent,'Bruno');
// When filtering produces an empty list, the input remains inside the keyboard trap.
field('history-search').value='none';field('history-search').oninput();controls=[field('history-close'),field('new-chat'),field('history-search')];field('history-search').focus();let prevented=false;handlers.get('keydown')({key:'Tab',shiftKey:false,preventDefault(){prevented=true;}});assert.ok(prevented);assert.equal(document.activeElement,field('history-close'));
field('history-close').focus();handlers.get('keydown')({key:'Tab',shiftKey:true,preventDefault(){}});assert.equal(document.activeElement,field('history-search'));
assert.equal(calls.filter(([,o])=>o.method==='POST').length,0);api.disconnect();field('history-search').value='';field('history-search').oninput();assert.equal(field('history-list').children.length,0);assert.equal(field('history-status').textContent,'Sign in to view your chats.');view.close();
console.log('History search passed: Unicode/literal titles, family/archived filtering, no synchronous body fetch on typing, deferred latest query, identity/close guards and input focus trap');

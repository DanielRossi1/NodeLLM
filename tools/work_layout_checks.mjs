import assert from 'node:assert/strict';
import * as layout from '../web/work-layout.js';
class Element{
 constructor(tag){this.tag=tag;this.children=[];this.dataset={};this.attributes={};this.classList={add:value=>this.className=value};}
 append(...items){this.children.push(...items);}
 replaceChildren(...items){this.children=[...items];}
 setAttribute(key,value){this.attributes[key]=value;}
}
globalThis.document={createElement:tag=>new Element(tag)};
const descendants=root=>[root,...root.children.flatMap(descendants)];
const find=(root,label)=>descendants(root).find(element=>element.textContent===label);
const hostile='<img src=x onerror=alert(1)>',project={id:'owned-project',title:hostile};
let selected=null,created=0,renamed=0,opened=null,homes=0,backs=0,toggles=0;const errors=[];
const home=new Element('section');
layout.landing(home,[project],()=>created++,id=>selected=id,message=>errors.push(message));
assert.equal(selected,null);assert.equal(created,0);
assert.equal(find(home,hostile).tag,'button');assert.equal(find(home,hostile).dataset.projectId,project.id);
assert(!descendants(home).some(element=>'innerHTML' in element));
await find(home,hostile).onclick();assert.equal(selected,project.id);
await find(home,'New project').onclick();assert.equal(created,1);
const bar=new Element('div');
layout.bar(bar,project,{files:false,home:()=>homes++,back:()=>backs++,toggleFiles:()=>toggles++,actions:[['Rename',()=>renamed++]]},message=>errors.push(message));
assert.equal(renamed+homes+backs+toggles,0,'building the bar must not navigate');
assert.equal(find(bar,hostile).tag,'button');assert.equal(find(bar,hostile).dataset.projectView,'conversations');
assert.equal(find(bar,'Files').attributes['aria-pressed'],'false');assert.equal(find(bar,'Files').dataset.projectView,'files');
assert.equal(find(bar,'←').attributes['aria-label'],'All projects');
await find(bar,'Files').onclick();assert.equal(toggles,1);await find(bar,hostile).onclick();assert.equal(homes,1);
await find(bar,'←').onclick();assert.equal(backs,1);await find(bar,'Rename').onclick();assert.equal(renamed,1);
layout.bar(bar,project,{files:true,home(){},back(){},toggleFiles(){},actions:[]},message=>errors.push(message));
assert.equal(find(bar,'Files').attributes['aria-pressed'],'true');assert.equal(bar.children.filter(e=>e.textContent==='Files').length,1,'rebuild replaces the bar');
const panel=new Element('section');
layout.conversations(panel,[{id:'chat',title:hostile}],id=>opened=id,message=>errors.push(message));
assert.equal(opened,null);assert(!descendants(panel).some(element=>element.textContent==='New conversation'),'the composer starts conversations');
const chats=panel.children.at(-1);await find(chats,hostile).onclick();assert.equal(opened,'chat');
const empty=new Element('section');layout.conversations(empty,[],()=>{},message=>errors.push(message));
assert.match(descendants(empty).at(-1).textContent,/Write below/);
const failure=layout.button('Try',()=>{throw Error('Unavailable');},message=>errors.push(message));
await failure.onclick();assert.deepEqual(errors,['Unavailable']);
console.log('Work layout passed: literal titles, project bar with explicit navigation, Files state, composer-first conversations and actionable errors');

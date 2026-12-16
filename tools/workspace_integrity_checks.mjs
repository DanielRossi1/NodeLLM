import assert from 'node:assert/strict';
import * as integrity from '../web/workspace-integrity.js';
import * as api from '../web/api.js';
import * as history from '../web/chat-history.js';
let assertions=0;const check=(value,message)=>{assert.ok(value,message);assertions++;};
const id='00000000-0000-4000-8000-000000000001';
class Element{
 constructor(tag){this.tag=tag;this.children=[];this.dataset={};this.attributes={};this.hidden=false;}
 append(...values){this.children.push(...values);}replaceChildren(){this.children=[];}
 setAttribute(k,v){this.attributes[k]=v;}
}
globalThis.document={createElement:tag=>new Element(tag)};
globalThis.window={};
check(integrity.catalog({chats:[]})===null,'Legacy absent unreadable stays healthy');
check(integrity.catalog({unreadable:[]})===null,'Empty unreadable stays healthy');
for(const value of [null,false,'bad',[id,id],['<img src=x onerror=alert(1)>'],[1],Array(101).fill(id)]){
 assert.throws(()=>integrity.catalog({unreadable:value}));assertions++;
}
assert.throws(()=>integrity.catalog({unreadable:[id]},'arbitrary'));assertions++;
const root=new Element('div'),notice=integrity.catalog({unreadable:[id]});integrity.render(root,notice);
check(!root.hidden&&root.children[0].tag==='details','Persistent disclosure');
check(root.children[0].children[0].textContent==='1 saved conversation cannot be read.','Bounded count only');
check(!JSON.stringify(root).includes(id),'UUID never rendered');
check(root.attributes.role==='status'&&root.attributes['aria-live']==='polite','Accessible notice');
root.children[0].open=true;const same=root.children[0];integrity.render(root,notice);
check(root.children[0]===same&&same.open,'Identical update preserves disclosure choice');
integrity.render(root,null);check(root.hidden&&!root.children.length,'Healthy state clears warning');
const projects=integrity.catalog({unreadable:[id]},'projects');check(projects.title.includes('project')&&projects.body.includes('limit'),'Project quota explanation');
let calls=[],mode='damaged',resolveBranch;
globalThis.fetch=async(path,options)=>{
 calls.push({path,method:options.method||'GET'});
 const json=(data,status=200)=>new Response(JSON.stringify(data),{status});
 if(path==='/api/session')return json({userId:'synthetic'});
 if(path.endsWith('/branches')){
  if(mode==='pending')return new Promise(resolve=>{resolveBranch=resolve;});
  if(mode==='healthy')return json({branches:[{id:'healthy'}]});
  if(mode==='transport')throw Error('Synthetic transport');
  return json({code:mode==='damaged'?'WORKSPACE_DAMAGED':'OTHER',message:'Synthetic refusal'},mode==='unauthorized'?401:503);
 }
 return json({id:'healthy',title:'Available',messages:[{type:'user',text:'Kept text'}]});
};
await api.connect('synthetic-key');
const rows=await history.load('healthy');
check(rows.length===1&&rows[0].text==='Kept text','Readable chat opens after known incomplete family');
check(history.versions().integrity&&history.versions().branches.length===0,'No fabricated versions');
check(calls.every(c=>c.method==='GET'),'Open never posts or runs inference');
for(const failure of ['other','unauthorized','transport']){mode=failure;const outcome=await history.load('healthy').then(value=>({value}),error=>({error}));assertions++;if(failure==='unauthorized')assert.deepEqual(outcome,{value:null},'A revoked key ends the open chat quietly: the reset tells the user');else assert.ok(outcome.error,failure);}
mode='healthy';await history.load('healthy');check(!history.versions().integrity,'Healthy reload clears warning');
mode='pending';const pending=history.load('healthy');await new Promise(r=>setImmediate(r));history.reset();
resolveBranch(new Response(JSON.stringify({code:'WORKSPACE_DAMAGED',message:'Late'}),{status:503}));
check(await pending===null&&!history.versions().integrity,'Late failure cannot pollute reset conversation');
api.disconnect();console.log(JSON.stringify({passed:true,assertions,scope:'WORKSPACE_INTEGRITY_HELPER_AND_CHAT_LOAD',phoneActions:0,nativeInferences:0}));

import assert from 'node:assert/strict';
import * as context from '../web/work-context.js';
import * as api from '../web/api.js';
import * as history from '../web/chat-history.js';
const events=[];globalThis.window={dispatchEvent:event=>events.push(event.type)};
let calls=[],live=['project-a'];globalThis.fetch=async(path,options={})=>{
 const body=options.body?JSON.parse(options.body):null;calls.push([path,body]);
 if(path==='/api/session')return new Response('{}');
 if(path==='/api/profile')return new Response('{"historyEnabled":true}');
 if(path==='/api/chats')return new Response(JSON.stringify({id:'chat',...body}));
 if(path==='/api/projects')return new Response(JSON.stringify({projects:live.map(id=>({id}))}));
 throw Error(path);
};
await api.connect('test');context.select('work','project-a');history.reset();
await history.save([{type:'user',text:'Build this'}]);assert.equal(calls.find(([p])=>p==='/api/chats')[1].projectId,'project-a');
// the selected project was deleted meanwhile, so the chat is saved without it.
live=[];history.reset();calls=[];await history.save([{type:'user',text:'Deleted project chat'}]);assert(!Object.hasOwn(calls.find(([p])=>p==='/api/chats')[1],'projectId'),'a deleted project is not sent');live=['project-a'];
context.select('chat');history.reset();calls=[];await history.save([{type:'user',text:'Normal chat'}]);
assert(!Object.hasOwn(calls.find(([p])=>p==='/api/chats')[1],'projectId'));
history.reset();calls=[];await history.save([{type:'user',text:'a'.repeat(99)+'🚀'}]);
assert.equal(calls.find(([p])=>p==='/api/chats')[1].title,'a'.repeat(99),'New chat titles must not end in half an emoji');
context.select('work','project-b',true);assert.deepEqual(context.state(),{mode:'work',project:'project-b',conversation:true});
context.showChat(false);assert.equal(context.projectId(),'project-b');assert(!context.state().conversation);
context.select('work','project-c',true);context.forget('project-other');assert.equal(context.projectId(),'project-c','forgetting another project keeps the selection');
context.forget('project-c');assert.deepEqual(context.state(),{mode:'work',project:null,conversation:false},'a deleted project returns to the project list');
context.select('chat');context.forget('project-c');assert.equal(context.state().mode,'chat');
context.clear();assert.equal(context.projectId(),null);api.disconnect();
console.log('Work context passed: explicit project capture, normal chats unchanged, deleted project forgotten and identity reset');

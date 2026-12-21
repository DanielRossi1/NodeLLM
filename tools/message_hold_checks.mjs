import assert from 'node:assert/strict';
import {bind} from '../web/message-hold.js';
import {range,without} from '../web/chat-exchange.js';
const handlers=new Map(),scrollHandlers=new Map();let callback=null,opened=0,last=null;
const originalSet=setTimeout,originalClear=clearTimeout;
globalThis.setTimeout=(fn,ms)=>{assert.equal(ms,600);callback=fn;return 1;};
globalThis.clearTimeout=()=>{callback=null;};
const scroll={addEventListener:(name,fn)=>scrollHandlers.set(name,fn),removeEventListener:name=>scrollHandlers.delete(name)};
const list={addEventListener:(name,fn)=>handlers.set(name,fn),removeEventListener:name=>handlers.delete(name),closest:()=>scroll};
const row={isConnected:true};
const target=(interactive=false)=>({closest:selector=>selector.startsWith('.message')?row:interactive?{}:null});
const pointer=(fields={})=>({target:target(),pointerType:'touch',pointerId:1,isPrimary:true,clientX:10,clientY:20,preventDefault(){this.prevented=true;},stopImmediatePropagation(){this.stopped=true;},...fields});
const release=bind(list,(...args)=>{opened++;last=args;return true;});
const fire=()=>{const fn=callback;callback=null;fn?.();};
handlers.get('pointerdown')(pointer());fire();assert.equal(opened,1);assert.deepEqual(last,[row,10,20]);
for(const name of ['pointerup','pointercancel','pointerleave']){handlers.get('pointerdown')(pointer());handlers.get(name)(pointer());fire();assert.equal(opened,1);}
handlers.get('pointerdown')(pointer());handlers.get('pointermove')(pointer({clientX:19}));fire();assert.equal(opened,1);
handlers.get('pointerdown')(pointer());scrollHandlers.get('scroll')();fire();assert.equal(opened,1);
handlers.get('pointerdown')(pointer({target:target(true)}));fire();assert.equal(opened,1);
handlers.get('pointerdown')(pointer({pointerType:'mouse'}));fire();assert.equal(opened,1);
handlers.get('pointerdown')(pointer({isPrimary:false}));fire();assert.equal(opened,1);
handlers.get('pointerdown')(pointer());row.isConnected=false;fire();assert.equal(opened,1);row.isConnected=true;
handlers.get('pointerdown')(pointer({pointerType:'pen'}));fire();assert.equal(opened,2);
const click=pointer();handlers.get('click')(click);assert.ok(click.prevented && click.stopped);
const context=pointer();handlers.get('contextmenu')(context);assert.ok(context.prevented);assert.equal(opened,3);
const key=pointer({key:'F10',shiftKey:true});handlers.get('keydown')(key);assert.ok(key.prevented);assert.equal(opened,4);
const link=pointer({target:target(true)});handlers.get('contextmenu')(link);assert.equal(opened,4);assert.equal(link.prevented,undefined);
release();assert.equal(handlers.size,0);assert.equal(scrollHandlers.size,0);
// Regression: an opened menu clears the phone's own text selection, whose handles and toolbar would sit over it.
let cleared=0;globalThis.getSelection=()=>({removeAllRanges(){cleared++;}});
const again=bind(list,()=>true);handlers.get('pointerdown')(pointer());fire();assert.equal(cleared,1,'the selection is cleared when the menu opens');
again();const refused=bind(list,()=>false);handlers.get('pointerdown')(pointer());fire();assert.equal(cleared,1,'no menu opened: the selection stays');refused();again();
globalThis.setTimeout=originalSet;globalThis.clearTimeout=originalClear;
const messages=[{type:'user',text:'Q1'},{type:'tool',text:'Tool'},{type:'assistant',text:'A1'},{type:'user',text:'Q2'},{type:'assistant',text:'A2'}];
for(const index of [0,1,2]){assert.deepEqual(range(messages,index),{start:0,count:3});assert.deepEqual(without(messages,index),messages.slice(3));}
assert.deepEqual(without(messages,4),messages.slice(0,3));assert.equal(messages.length,5);
assert.deepEqual(without([{type:'assistant'}],0),[]);assert.throws(()=>range(messages,-1));assert.throws(()=>range(messages,5));
console.log('Message hold checks passed: touch/pen, scroll/move/up/cancel/leave, embedded controls, keyboard/right click, no ghost click/stale row, complete exchange bounds');

import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as controls from '../web/tool-controls.js';
const fields = new Map(),documentListeners=new Map();let focused=0;
const node = () => ({value:0,textContent:'',hidden:true,disabled:true,attrs:{},setAttribute(k,v){this.attrs[k]=v;},contains:()=>false,focus(){focused++;}});
for (const id of ['composer-plus','composer-menu','tool-selection-note','chat-effort','chat-effort-value','chat-approvals','chat-approvals-value']) fields.set(id,node());
const buttons = ['web.search','deep.research','code.run','web.images','mcp.call'].map(tool=>({...node(),dataset:{tool},querySelector:()=>node()}));
fields.get('composer-menu').querySelectorAll = () => buttons;
const menuListeners=new Map();fields.get('composer-menu').addEventListener=(name,fn)=>menuListeners.set(name,fn);fields.get('composer-menu').removeEventListener=name=>menuListeners.delete(name);
fields.get('composer-menu').querySelector = () => node(); // the Skills entry inside the menu (it opens the sheet)
globalThis.document = {querySelector:selector=>fields.get(selector.slice(1)),addEventListener:(name,fn)=>documentListeners.set(name,fn),removeEventListener:name=>documentListeners.delete(name)};
const listeners=new Map();
globalThis.window = {addEventListener:(name,fn)=>listeners.set(name,fn),removeEventListener:name=>listeners.delete(name)};
let fail = false, patches = [], modelTools=true, protocol=null,codeAvailable=true,webTools=[];
globalThis.fetch = async (path,options) => {
  if (path === '/api/session') return new Response('{"userId":"first"}');
  if (path === '/api/profile' && options.method === 'PATCH') { patches.push(JSON.parse(options.body)); return fail ? new Response('{"message":"Save failed"}',{status:503}) : new Response('{}'); }
  if (path === '/api/profile') return new Response('{"thinkingEffort":"medium","approvalMode":"auto_read"}');
  if (path === '/api/tools') return new Response(JSON.stringify({tools:[{id:'code.run',available:codeAvailable,ready:true,policy:codeAvailable?'ASK':'DENY'},...webTools]}));
  if (path === '/api/capabilities') return new Response(JSON.stringify({models:[{tools:modelTools,toolProtocol:protocol}]}));
  throw new Error(path);
};
await api.connect('test');
const tick = () => new Promise(resolve=>setImmediate(resolve));
let cleanup = controls.bind(); await tick();
documentListeners.get('keydown')({key:'Escape',preventDefault(){}});assert.equal(focused,0,'A hidden composer menu must not steal focus from the history drawer');
fields.get('composer-menu').hidden=false;documentListeners.get('keydown')({key:'Escape',defaultPrevented:true,preventDefault(){}});assert.equal(fields.get('composer-menu').hidden,false,'Another overlay already handled Escape');
documentListeners.get('keydown')({key:'Escape',preventDefault(){}});assert.equal(fields.get('composer-menu').hidden,true);assert.equal(focused,1);
// Regression (real camera test): the + menu stayed open over the draft chip after Take photo; every attach action now closes it, other controls do not.
const menu=fields.get('composer-menu'),attach=id=>({target:{closest:selector=>selector==='.attach-action'?{id}:null}});
for(const id of ['attach-file','attach-image','take-photo']){menu.hidden=false;menuListeners.get('click')(attach(id));assert.equal(menu.hidden,true,`${id} closes the menu`);assert.equal(fields.get('composer-plus').attrs['aria-expanded'],'false');}
menu.hidden=false;menuListeners.get('click')({target:{closest:()=>null}});assert.equal(menu.hidden,false,'other menu controls keep it open');menu.hidden=true;
assert.equal(fields.get('chat-effort').value,2); assert.equal(fields.get('chat-approvals').value,1);
assert.equal(buttons.find(b=>b.dataset.tool === 'code.run').disabled,false);
assert.ok(buttons.filter(b=>b.dataset.tool !== 'code.run').every(b=>b.disabled));
const code=buttons.find(b=>b.dataset.tool==='code.run');code.onclick();assert.deepEqual(controls.mode(),['code.run']);
modelTools=false;await listeners.get('nodellm:updated')();assert.equal(code.disabled,true);assert.deepEqual(controls.mode(),[]);
modelTools=true;await listeners.get('nodellm:updated')();assert.equal(code.disabled,false);
codeAvailable=false;await listeners.get('nodellm:updated')();assert.equal(code.disabled,true,'Code execution is off when no language is turned on');
codeAvailable=true;await listeners.get('nodellm:updated')();assert.equal(code.disabled,false);code.onclick();assert.deepEqual(controls.mode(),['code.run']);code.onclick();assert.deepEqual(controls.mode(),[]);
const web=buttons.find(b=>b.dataset.tool==='web.search');
webTools=[{id:'web.search',available:false,ready:true,policy:'DENY'},{id:'web.fetch',available:true,ready:true,policy:'ALLOW'}];
await listeners.get('nodellm:updated')();assert.equal(web.disabled,false);web.onclick();assert.deepEqual(controls.mode(),['web.fetch']);web.onclick();
webTools[0].available=true;webTools[1].available=false;await listeners.get('nodellm:updated')();web.onclick();assert.deepEqual(controls.mode(),['web.search']);web.onclick();
webTools.forEach(tool=>tool.available=false);await listeners.get('nodellm:updated')();assert.equal(web.disabled,true);assert.deepEqual(controls.mode(),[]);
const mcp=buttons.find(b=>b.dataset.tool==='mcp.call');webTools=[{id:'mcp.tools',available:true,ready:true,policy:'ALLOW'},{id:'mcp.call',available:true,ready:true,policy:'ASK'}];
await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,false);mcp.onclick();assert.deepEqual(controls.mode(),['mcp.tools','mcp.call'],'MCP offers discovery together with calls');mcp.onclick();
webTools=[];await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,true,'MCP without configured servers stays off');
protocol='node-xml-v1';await listeners.get('nodellm:updated')();assert.ok(fields.get('tool-selection-note').textContent.includes('no tool format of its own'),'generic tool format is explained');
protocol='qwen-xml-v1';await listeners.get('nodellm:updated')();assert.equal(fields.get('tool-selection-note').textContent,'');
fields.get('chat-approvals').value=2; fields.get('chat-approvals').oninput(); fields.get('chat-approvals').onchange();
await controls.flush(); assert.deepEqual(patches.at(-1),{approvalMode:'auto_allowed'});
fail=true; fields.get('chat-effort').value=3; fields.get('chat-effort').oninput(); fields.get('chat-effort').onchange();
await assert.rejects(controls.flush(),/Save failed/); cleanup();
cleanup=controls.bind(); await tick(); await controls.flush();
assert.equal(controls.preferences().thinkingEffort,'medium','Reloading restores the saved preference after a failed save');
cleanup(); api.disconnect();
assert.equal(listeners.size,0);assert.equal(menuListeners.size,0);
console.log('Chat options checks passed: independent saved sliders, real availability, failed-save recovery after remount');

import assert from 'node:assert/strict';
import * as api from '../web/api.js';
import * as controls from '../web/tool-controls.js';
const fields = new Map(),documentListeners=new Map();let focused=0;
const node = () => ({value:0,textContent:'',hidden:true,disabled:true,attrs:{},setAttribute(k,v){this.attrs[k]=v;},contains:()=>false,focus(){focused++;}});
for (const id of ['composer-plus','composer-menu','tool-selection-note','chat-effort','chat-effort-value','chat-approvals','chat-approvals-value']) fields.set(id,node());
const buttons = ['web.search','deep.research','code.run','web.images','mcp.call'].map(tool=>{const parts={span:node(),small:node()};return {...node(),dataset:{tool},querySelector:selector=>parts[selector]};});
const smallText = button => button.querySelector('small').textContent;
fields.get('composer-menu').querySelectorAll = () => buttons;
const menuListeners=new Map();fields.get('composer-menu').addEventListener=(name,fn)=>menuListeners.set(name,fn);fields.get('composer-menu').removeEventListener=name=>menuListeners.delete(name);
fields.get('composer-menu').querySelector = () => node(); // the Skills entry inside the menu (it opens the sheet)
globalThis.document = {querySelector:selector=>fields.get(selector.slice(1)),addEventListener:(name,fn)=>documentListeners.set(name,fn),removeEventListener:name=>documentListeners.delete(name)};
const listeners=new Map();
globalThis.window = {addEventListener:(name,fn)=>listeners.set(name,fn),removeEventListener:name=>listeners.delete(name)};
let storedChatTools, profileFail = false, profileLoads = 0, fail = false, patches = [], modelTools=true, protocol=null,codeAvailable=true,codePolicy='ASK',webTools=[];
globalThis.fetch = async (path,options) => {
  if (path === '/api/session') return new Response('{"userId":"first"}');
  if (path === '/api/profile' && options.method === 'PATCH') { patches.push(JSON.parse(options.body)); if (!fail && 'chatTools' in patches.at(-1)) storedChatTools = patches.at(-1).chatTools; return fail ? new Response('{"message":"Save failed"}',{status:503}) : new Response('{}'); }
  if (path === '/api/profile') profileLoads++;
  if (path === '/api/profile' && profileFail) return new Response('{"message":"Profile unavailable"}',{status:503});
  if (path === '/api/profile') return new Response(JSON.stringify({thinkingEffort:'medium',approvalMode:'auto_read',...(storedChatTools===undefined?{}:{chatTools:storedChatTools})}));
  if (path === '/api/tools') return new Response(JSON.stringify({tools:[{id:'code.run',available:codeAvailable,ready:true,policy:codeAvailable?codePolicy:'DENY'},...webTools]}));
  if (path === '/api/capabilities') return new Response(JSON.stringify({models:[{tools:modelTools,toolProtocol:protocol}]}));
  throw new Error(path);
};
await api.connect('test');
const tick = () => new Promise(resolve=>setImmediate(resolve));
let cleanup = controls.bind(); await tick();
documentListeners.get('keydown')({key:'Escape',preventDefault(){}});assert.equal(focused,0,'A hidden composer menu must not steal focus from the history drawer');
fields.get('composer-menu').hidden=false;documentListeners.get('keydown')({key:'Escape',defaultPrevented:true,preventDefault(){}});assert.equal(fields.get('composer-menu').hidden,false,'Another overlay already handled Escape');
documentListeners.get('keydown')({key:'Escape',preventDefault(){}});assert.equal(fields.get('composer-menu').hidden,true);assert.equal(focused,1);
const menu=fields.get('composer-menu'); // the attach actions live in the composer island now, not in this menu
assert.equal(fields.get('chat-effort').value,2); assert.equal(fields.get('chat-approvals').value,1);
assert.equal(buttons.find(b=>b.dataset.tool === 'code.run').disabled,false);
assert.ok(buttons.filter(b=>b.dataset.tool !== 'code.run').every(b=>b.disabled));
const code=buttons.find(b=>b.dataset.tool==='code.run');assert.equal(smallText(code),'Off','an enabled row shows Off until it is turned on');code.onclick();assert.equal(smallText(code),'On','a selected row shows On');assert.deepEqual(controls.mode(),['code.run']);code.onclick();assert.equal(smallText(code),'Off');code.onclick();
modelTools=false;await listeners.get('nodellm:updated')();assert.equal(code.disabled,true);assert.deepEqual(controls.mode(),[]);
modelTools=true;await listeners.get('nodellm:updated')();assert.equal(code.disabled,false);assert.deepEqual(controls.mode(),['code.run'],'the saved choice returns with the next tool-capable model');code.onclick();
codeAvailable=false;await listeners.get('nodellm:updated')();assert.equal(code.disabled,true,'Code execution is off when no language is turned on');
codeAvailable=true;await listeners.get('nodellm:updated')();assert.equal(code.disabled,false);code.onclick();assert.deepEqual(controls.mode(),['code.run']);code.onclick();assert.deepEqual(controls.mode(),[]);
const web=buttons.find(b=>b.dataset.tool==='web.search');
webTools=[{id:'web.search',available:false,ready:false,policy:'ASK'}];await listeners.get('nodellm:updated')();assert.equal(web.disabled,true);assert.equal(smallText(web),'Setup required','a row that needs setup says so');
webTools=[];
webTools=[{id:'web.search',available:false,ready:true,policy:'DENY'},{id:'web.fetch',available:true,ready:true,policy:'ALLOW'}];
await listeners.get('nodellm:updated')();assert.equal(web.disabled,false);web.onclick();assert.deepEqual(controls.mode(),['web.fetch']);web.onclick();
webTools[0].available=true;webTools[0].policy='ASK';webTools[1].available=false;await listeners.get('nodellm:updated')();web.onclick();assert.deepEqual(controls.mode(),['web.search']);web.onclick();
webTools.forEach(tool=>tool.available=false);await listeners.get('nodellm:updated')();assert.equal(web.disabled,true);assert.deepEqual(controls.mode(),[]);
const mcp=buttons.find(b=>b.dataset.tool==='mcp.call');webTools=[{id:'mcp.tools',available:true,ready:true,policy:'ALLOW'},{id:'mcp.call',available:true,ready:true,policy:'ASK'}];
await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,false);mcp.onclick();assert.deepEqual(controls.mode(),['mcp.tools','mcp.call'],'MCP offers discovery together with calls');mcp.onclick();
assert.equal(controls.mode().includes('mcp.call'),false);assert.deepEqual(controls.voiceMode().filter(tool=>tool.startsWith('mcp.')),['mcp.tools','mcp.call'],'a hands-free turn carries MCP when offered, though the + menu toggle is off');
webTools=[];await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,true,'MCP without configured servers stays off');assert.equal(controls.voiceMode().some(tool=>tool.startsWith('mcp.')),false,'no MCP offered: hands-free sends none');
// Regression: a DENY tool (MCP for non-owners, node policy) renders disabled with an explanation, is not toggled by click, and never reaches requests.
const OWNER_ONLY='Only the node owner can use this';
webTools=[{id:'mcp.tools',available:true,ready:true,policy:'DENY'},{id:'mcp.call',available:true,ready:true,policy:'DENY'}];
await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,true,'DENY MCP renders disabled');assert.equal(mcp.title,OWNER_ONLY);
mcp.onclick();assert.deepEqual(controls.mode(),[],'DENY MCP is not toggled by click');assert.deepEqual(controls.voiceMode().filter(tool=>tool.startsWith('mcp.')),[],'DENY MCP never reaches a hands-free turn');assert.equal(mcp.attrs['aria-pressed'],'false');
webTools=[{id:'mcp.tools',available:true,ready:true,policy:'ALLOW'},{id:'mcp.call',available:true,ready:true,policy:'DENY'}];
await listeners.get('nodellm:updated')();assert.equal(mcp.disabled,true,'MCP call denied keeps MCP off even when discovery is allowed');assert.deepEqual(controls.mode(),[]);
webTools=[];
codePolicy='DENY';await listeners.get('nodellm:updated')();assert.equal(code.disabled,true,'DENY code execution renders disabled');assert.equal(code.title,OWNER_ONLY);assert.equal(smallText(code),'Denied','a disabled row keeps its reason instead of On/Off');
code.onclick();assert.deepEqual(controls.mode(),[],'DENY code execution is not toggled by click');codePolicy='ASK';
await listeners.get('nodellm:updated')();assert.equal(code.disabled,false,'ASK code execution is offered again');code.onclick();assert.deepEqual(controls.mode(),['code.run']);code.onclick();assert.deepEqual(controls.mode(),[]);
protocol='node-xml-v1';await listeners.get('nodellm:updated')();assert.ok(fields.get('tool-selection-note').textContent.includes('no tool format of its own'),'generic tool format is explained');
protocol='qwen-xml-v1';await listeners.get('nodellm:updated')();assert.equal(fields.get('tool-selection-note').textContent,'');
fields.get('chat-approvals').value=2; fields.get('chat-approvals').oninput(); fields.get('chat-approvals').onchange();
await controls.flush(); assert.deepEqual(patches.at(-1),{approvalMode:'auto_allowed'});
fail=true; fields.get('chat-effort').value=3; fields.get('chat-effort').oninput(); fields.get('chat-effort').onchange();
// A refused save is shown, does not block Send, and returns the slider and its label to the saved value.
await controls.flush();
assert.equal(fields.get('chat-effort').value,2,'a failed save reverts the effort slider to the saved value');
assert.equal(fields.get('chat-effort-value').textContent,'Medium','a failed save reverts the effort label');
assert.equal(controls.preferences().thinkingEffort,'medium','a failed save is not sent with the next request');
assert.equal(fields.get('tool-selection-note').textContent,'Save failed');
fail=false; cleanup();
// Regression: a failed initial load must not make every Send throw; the next flush retries it.
profileFail=true; cleanup=controls.bind(); await tick();
await controls.flush(); // resolves even though the load was refused
profileFail=false; const loadsBefore=profileLoads; await controls.flush();
assert.ok(profileLoads>loadsBefore,'the next flush retries the initial load');
assert.equal(fields.get('chat-effort').value,2,'the retried load applies the saved profile');
await controls.flush(); assert.equal(profileLoads,loadsBefore+1,'a successful load is not repeated');
cleanup();
cleanup=controls.bind(); await tick(); await controls.flush();
assert.equal(controls.preferences().thinkingEffort,'medium','Reloading restores the saved preference after a failed save');
cleanup();
// Regression: tool choices are a saved preference. With none saved, MCP is on when the node offers it; a toggle is saved and comes back after a restart.
const restart = async () => { api.disconnect(); await api.connect('restart'); const stop = controls.bind(); await tick(); await controls.flush(); return stop; };
webTools=[{id:'mcp.tools',available:true,ready:true,policy:'ALLOW'},{id:'mcp.call',available:true,ready:true,policy:'ASK'}];
storedChatTools=undefined; cleanup=await restart();
assert.deepEqual(controls.mode().filter(tool=>tool.startsWith('mcp.')),['mcp.tools','mcp.call'],'no saved choice: MCP is on by default when offered');
mcp.onclick(); await controls.flush(); assert.equal(storedChatTools,'','turning MCP off is saved as an empty choice');
cleanup(); cleanup=await restart(); assert.equal(controls.mode().includes('mcp.call'),false,'a saved empty choice stays off after a restart');
mcp.onclick(); code.onclick(); await controls.flush(); assert.equal(storedChatTools,'mcp.call,code.run');
cleanup(); cleanup=await restart(); assert.deepEqual(controls.mode().sort(),['code.run','mcp.call','mcp.tools'],'saved choices return after a restart');
webTools=[{id:'mcp.tools',available:true,ready:true,policy:'DENY'},{id:'mcp.call',available:true,ready:true,policy:'DENY'}];
cleanup(); cleanup=await restart(); assert.equal(controls.mode().includes('mcp.call'),false,'a saved MCP choice never overrides a DENY policy');
cleanup(); api.disconnect();
assert.equal(listeners.size,0);assert.equal(menuListeners.size,0);
console.log('Chat options checks passed: independent saved sliders, real availability, failed-save recovery after remount');
